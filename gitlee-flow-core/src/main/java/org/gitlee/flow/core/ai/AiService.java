package org.gitlee.flow.core.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.service.FailureClassifier;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

/**
 * AI 助手服务：生成流程草稿 / 选择器修复建议 / 清洗建议 / 失败诊断。
 * 双模式：AiConfigService.mode()="llm" 时调 LlmClient 并校验其输出，
 * 调用或解析失败自动回退本地规则并在 warnings 说明；否则纯本地规则（离线可用）。
 * 每个返回 Map 都含 mode 字段明示本次实际走的是 "llm" 还是 "local"。
 * 所有产出都只是草稿/建议，绝不自动应用到现有流程或选择器。
 * 纯规则逻辑抽为静态方法（generateFlowLocal 等），无 Spring 依赖可单测。
 */
@Service
public class AiService {

	private final AiConfigService configService;
	private final LlmClient llmClient;

	public AiService(AiConfigService configService, LlmClient llmClient) {
		this.configService = configService;
		this.llmClient = llmClient;
	}

	private boolean llmMode() {
		return configService != null && llmClient != null && configService.llmAvailable();
	}

	/**
	 * LLM 连接测试（供配置页「测试连接」）：本地模式直接说明无需测试；
	 * LLM 模式发一条最小请求测通断与耗时。返回 {mode, ok, message, model, latencyMs}，不抛异常。
	 */
	public Map<String, Object> testConnection() {
		Map<String, Object> result = new LinkedHashMap<>();
		if (!llmMode()) {
			result.put("mode", AiConfigService.MODE_LOCAL);
			result.put("ok", false);
			result.put("message", "当前为本地规则模式（未启用 LLM 或 provider/key/baseUrl/model 未配齐），无需连接测试");
			result.put("model", configService == null ? null : configService.view().get("model"));
			result.put("latencyMs", 0);
			return result;
		}
		long start = System.currentTimeMillis();
		try {
			String reply = llmClient.chat("你是连接测试助手，只回复 OK。", "ping");
			result.put("mode", AiConfigService.MODE_LLM);
			result.put("ok", true);
			result.put("message", "LLM 连接正常，模型回复：" + truncate(reply, 50));
		} catch (Exception e) {
			result.put("mode", AiConfigService.MODE_LLM);
			result.put("ok", false);
			result.put("message", "LLM 连接失败：" + e.getMessage());
		}
		result.put("model", configService.view().get("model"));
		result.put("latencyMs", System.currentTimeMillis() - start);
		return result;
	}

	// ============================================================ 生成流程

	/** 字段草稿定义：变量名 / 输出列名 / 猜测选择器 / text 或 attr(+属性名) */
	record FieldDef(String key, String label, String selector, String type, String attr) {
	}

	/** 流程计划（本地规则与 LLM 共用同一结构，再统一拼 mxGraphModel XML） */
	static final class FlowPlan {
		String flowName = "AI 生成采集流程";
		String url;
		boolean dynamic;
		boolean export;
		boolean webhook;
		String cronSuggestion = "";
		String explanation = "";
		List<FieldDef> fields = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
	}

	private record FieldRule(List<String> keywords, FieldDef def) {
	}

	private static final List<FieldRule> FIELD_RULES = List.of(
			new FieldRule(List.of("标题", "title", "headline"),
					new FieldDef("titles", "标题", "a", "text", null)),
			new FieldRule(List.of("链接", "网址", "url", "link", "href"),
					new FieldDef("links", "链接", "a", "attr", "href")),
			new FieldRule(List.of("价格", "售价", "price"),
					new FieldDef("prices", "价格", ".price, [class*=price]", "text", null)),
			new FieldRule(List.of("作者", "发布者", "author"),
					new FieldDef("authors", "作者", ".author, [class*=author]", "text", null)),
			new FieldRule(List.of("发布时间", "日期", "时间", "date", "time"),
					new FieldDef("dates", "日期", "time, .date, [class*=date]", "text", null)),
			new FieldRule(List.of("正文", "内容", "content"),
					new FieldDef("contents", "内容", ".content, article p, [class*=content]", "text", null)),
			new FieldRule(List.of("图片", "封面", "image", "img", "picture"),
					new FieldDef("images", "图片", "img", "attr", "src")),
			new FieldRule(List.of("摘要", "简介", "描述", "summary", "description", "desc"),
					new FieldDef("summaries", "摘要", ".summary, .desc, [class*=summary]", "text", null)),
			new FieldRule(List.of("销量", "销售量", "sales", "sold"),
					new FieldDef("sales", "销量", ".sales, [class*=sales], [class*=sold]", "text", null)),
			new FieldRule(List.of("评分", "星级", "rating", "score"),
					new FieldDef("ratings", "评分", ".rating, [class*=rating], [class*=score]", "text", null)),
			new FieldRule(List.of("名称", "名字", "name"),
					new FieldDef("names", "名称", ".name, [class*=name]", "text", null)),
			new FieldRule(List.of("品牌", "brand"),
					new FieldDef("brands", "品牌", ".brand, [class*=brand]", "text", null)),
			new FieldRule(List.of("库存", "stock"),
					new FieldDef("stocks", "库存", ".stock, [class*=stock]", "text", null)),
			new FieldRule(List.of("分类", "类目", "category"),
					new FieldDef("categories", "分类", ".category, [class*=category]", "text", null)),
			new FieldRule(List.of("地址", "address"),
					new FieldDef("addresses", "地址", ".address, [class*=address]", "text", null)),
			new FieldRule(List.of("电话", "手机", "phone", "tel"),
					new FieldDef("phones", "电话", ".phone, [class*=phone], [class*=tel]", "text", null)),
			new FieldRule(List.of("邮箱", "email", "mail"),
					new FieldDef("emails", "邮箱", ".email, [class*=email], [class*=mail]", "text", null)));

	private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s，。；、\"'<>）)】\\]]+");

	/**
	 * 按自然语言描述生成流程草稿。
	 * 返回 {mode, flowName, xml, nodes:[{shape,label}], explanation, warnings, cronSuggestion}，
	 * xml 为 mxGraphModel 格式（仿 docs/templates/01 新闻模板），可直接存为流程再在编辑器里改。
	 */
	public Map<String, Object> generateFlow(String description) {
		if (!llmMode()) {
			return generateFlowLocal(description);
		}
		try {
			String reply = llmClient.chat(
					"你是网页采集流程设计助手。只返回一个 JSON 对象，不要解释、不要代码围栏。结构："
							+ "{\"flowName\":\"流程名\",\"url\":\"目标URL或空\",\"dynamic\":false,"
							+ "\"export\":false,\"webhook\":false,\"cronSuggestion\":\"Quartz cron或空\","
							+ "\"explanation\":\"一句话说明\","
							+ "\"fields\":[{\"key\":\"英文变量名\",\"label\":\"中文列名\",\"selector\":\"CSS选择器\","
							+ "\"type\":\"text或attr\",\"attr\":\"attr时填href/src等\"}]}。"
							+ "dynamic 表示页面需要 JS 渲染；fields 至少一个，key 用英文驼峰或小写复数。",
					"需求描述：" + StringUtils.defaultString(description));
			FlowPlan plan = planFromLlmJson(extractJson(reply), description);
			return buildFlowResult(plan, AiConfigService.MODE_LLM);
		} catch (Exception e) {
			Map<String, Object> local = generateFlowLocal(description);
			addWarning(local, "LLM 生成失败，已回退本地规则：" + e.getMessage());
			return local;
		}
	}

	/** 本地规则生成（静态可测）：解析 URL/字段/动态页/定时/导出/通知关键词后拼 XML 草稿。 */
	public static Map<String, Object> generateFlowLocal(String description) {
		return buildFlowResult(planFromDescription(description), AiConfigService.MODE_LOCAL);
	}

	static FlowPlan planFromDescription(String description) {
		String desc = StringUtils.defaultString(description).trim();
		FlowPlan plan = new FlowPlan();
		plan.url = extractUrl(desc);
		// 关键词扫描前去掉 URL，避免路径里的 title/price 等词误触发字段
		String text = plan.url == null ? desc : desc.replace(plan.url, " ");
		String lower = text.toLowerCase(Locale.ROOT);

		plan.flowName = guessFlowName(lower);
		plan.fields = detectFields(lower);
		if (plan.fields.isEmpty()) {
			plan.fields = List.of(FIELD_RULES.get(0).def(), FIELD_RULES.get(1).def());
			plan.warnings.add("未识别到要采集的字段，默认采集标题与链接，可在编辑器里改变量节点");
		}
		plan.dynamic = containsAny(lower, "动态", "渲染", "单页", "懒加载", "滚动加载", "异步加载",
				"javascript", "spa", "vue", "react", "angular")
				|| containsKeyword(lower, "js");
		plan.export = containsAny(lower, "导出", "报表", "保存为文件", "下载为", "csv", "excel", "export");
		plan.webhook = containsAny(lower, "通知", "推送", "告警", "webhook", "企业微信", "钉钉", "飞书");
		plan.cronSuggestion = guessCron(text);
		if (plan.url == null) {
			plan.url = "https://example.com/";
			plan.warnings.add("描述中未找到 URL，已用 https://example.com/ 占位，请改成目标地址");
		}
		if (containsAny(lower, "接口", "json", "api")) {
			plan.warnings.add("描述提到接口/JSON：草稿仍用请求节点，JSON 接口可改用 jsonapi 节点按 JSON 路径提取");
		}
		plan.explanation = "抓取 " + plan.url + (plan.dynamic ? "（浏览器渲染，适合 JS 动态页）" : "（普通请求）")
				+ "，提取" + joinLabels(plan.fields) + "，清洗去重后循环输出"
				+ (plan.export ? "并导出 CSV" : "") + (plan.webhook ? "，并发送 Webhook 通知" : "")
				+ (plan.cronSuggestion.isEmpty() ? "" : "；建议定时 cron：" + plan.cronSuggestion) + "。";
		return plan;
	}

	/** 校验 LLM 返回的计划 JSON（字段/URL/节点计划），不合法抛异常触发本地回退。 */
	static FlowPlan planFromLlmJson(JSONObject json, String description) {
		if (json == null) {
			throw new IllegalStateException("LLM 未返回 JSON 对象");
		}
		FlowPlan plan = new FlowPlan();
		plan.flowName = StringUtils.defaultIfBlank(json.getString("flowName"), "AI 生成采集流程");
		plan.url = extractUrl(StringUtils.defaultString(json.getString("url")));
		if (plan.url == null) {
			plan.url = extractUrl(StringUtils.defaultString(description));
		}
		if (plan.url == null) {
			plan.url = "https://example.com/";
			plan.warnings.add("未确定目标 URL，已用 https://example.com/ 占位，请改成目标地址");
		}
		plan.dynamic = Boolean.TRUE.equals(json.getBoolean("dynamic"));
		plan.export = Boolean.TRUE.equals(json.getBoolean("export"));
		plan.webhook = Boolean.TRUE.equals(json.getBoolean("webhook"));
		plan.cronSuggestion = StringUtils.trimToEmpty(json.getString("cronSuggestion"));
		plan.explanation = StringUtils.trimToEmpty(json.getString("explanation"));
		JSONArray fields = json.getJSONArray("fields");
		if (fields == null || fields.isEmpty()) {
			throw new IllegalStateException("LLM 计划缺少 fields");
		}
		Set<String> seen = new LinkedHashSet<>();
		for (int i = 0; i < fields.size() && plan.fields.size() < 12; i++) {
			JSONObject f = fields.getJSONObject(i);
			if (f == null) {
				continue;
			}
			String key = StringUtils.trimToEmpty(f.getString("key"));
			String selector = StringUtils.trimToEmpty(f.getString("selector"));
			if (!key.matches("[A-Za-z_][A-Za-z0-9_]*") || selector.isEmpty() || !seen.add(key)) {
				continue;
			}
			String type = "attr".equalsIgnoreCase(StringUtils.trimToEmpty(f.getString("type"))) ? "attr" : "text";
			String attr = "attr".equals(type)
					? StringUtils.defaultIfBlank(StringUtils.trimToNull(f.getString("attr")), "href") : null;
			String label = StringUtils.defaultIfBlank(StringUtils.trimToNull(f.getString("label")), key);
			plan.fields.add(new FieldDef(key, label, selector, type, attr));
		}
		if (plan.fields.isEmpty()) {
			throw new IllegalStateException("LLM 计划的 fields 全部不合法");
		}
		if (plan.explanation.isEmpty()) {
			plan.explanation = "抓取 " + plan.url + "，提取" + joinLabels(plan.fields) + "，清洗去重后循环输出。";
		}
		return plan;
	}

	private static String joinLabels(List<FieldDef> fields) {
		List<String> labels = new ArrayList<>();
		for (FieldDef f : fields) {
			labels.add(f.label());
		}
		return String.join("、", labels);
	}

	static String extractUrl(String text) {
		if (text == null) {
			return null;
		}
		Matcher m = URL_PATTERN.matcher(text);
		if (!m.find()) {
			return null;
		}
		String url = m.group();
		while (!url.isEmpty() && ".,;:!?，。；：！？".indexOf(url.charAt(url.length() - 1)) >= 0) {
			url = url.substring(0, url.length() - 1);
		}
		return url.isEmpty() ? null : url;
	}

	private static String guessFlowName(String lower) {
		if (containsAny(lower, "新闻", "资讯", "news")) {
			return "新闻列表采集";
		}
		if (containsAny(lower, "商品", "电商", "价格", "product")) {
			return "商品采集";
		}
		if (containsAny(lower, "招聘", "职位", "岗位", "job")) {
			return "招聘采集";
		}
		if (containsAny(lower, "文章", "博客", "帖子", "blog")) {
			return "文章采集";
		}
		if (containsAny(lower, "房价", "房产", "房源")) {
			return "房源采集";
		}
		return "AI 生成采集流程";
	}

	/** 按字段关键词命中（英文词按词边界），结果按描述中首次出现顺序排列。 */
	static List<FieldDef> detectFields(String lowerText) {
		record Hit(int index, FieldDef def) {
		}
		List<Hit> hits = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		for (FieldRule rule : FIELD_RULES) {
			int best = -1;
			for (String kw : rule.keywords()) {
				int idx = keywordIndex(lowerText, kw);
				if (idx >= 0 && (best < 0 || idx < best)) {
					best = idx;
				}
			}
			if (best >= 0 && seen.add(rule.def().key())) {
				hits.add(new Hit(best, rule.def()));
			}
		}
		hits.sort(Comparator.comparingInt(Hit::index));
		List<FieldDef> out = new ArrayList<>();
		for (Hit h : hits) {
			out.add(h.def());
		}
		return out;
	}

	/** 定时关键词 -> Quartz cron 建议（与模板 06 的 "0 0/30 * * * ?" 同格式）；无定时意图返回 ""。 */
	static String guessCron(String text) {
		String t = StringUtils.defaultString(text);
		Matcher m = Pattern.compile("每\\s*(\\d+)\\s*分钟").matcher(t);
		if (m.find()) {
			return "0 0/" + m.group(1) + " * * * ?";
		}
		if (t.contains("每半小时")) {
			return "0 0/30 * * * ?";
		}
		m = Pattern.compile("每\\s*(\\d+)\\s*小时").matcher(t);
		if (m.find()) {
			return "0 0 0/" + m.group(1) + " * * ?";
		}
		if (t.contains("每小时")) {
			return "0 0 * * * ?";
		}
		m = Pattern.compile("每[天日][^0-9]{0,6}(\\d{1,2})\\s*[:：点]\\s*(\\d{1,2})?").matcher(t);
		if (m.find()) {
			int hour = Integer.parseInt(m.group(1));
			int minute = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
			if (hour <= 23 && minute <= 59) {
				return "0 " + minute + " " + hour + " * * ?";
			}
		}
		if (t.contains("每天") || t.contains("每日")) {
			return "0 0 9 * * ?";
		}
		m = Pattern.compile("每周([一二三四五六日天])").matcher(t);
		if (m.find()) {
			String day = switch (m.group(1)) {
				case "一" -> "MON";
				case "二" -> "TUE";
				case "三" -> "WED";
				case "四" -> "THU";
				case "五" -> "FRI";
				case "六" -> "SAT";
				default -> "SUN";
			};
			return "0 0 9 ? * " + day;
		}
		if (t.contains("每周")) {
			return "0 0 9 ? * MON";
		}
		m = Pattern.compile("每月\\s*(\\d{1,2})\\s*[号日]").matcher(t);
		if (m.find()) {
			return "0 0 9 " + m.group(1) + " * ?";
		}
		if (containsAny(t, "定时", "定期") || t.toLowerCase(Locale.ROOT).contains("cron")) {
			return "0 0 9 * * ?";
		}
		return "";
	}

	/** 计划 -> mxGraphModel XML 草稿 + 结果 Map（仿 docs/templates/01 的节点/边/JsonProperty 格式）。 */
	static Map<String, Object> buildFlowResult(FlowPlan plan, String mode) {
		List<String> warnings = new ArrayList<>(plan.warnings);
		warnings.add("选择器为草稿猜测，运行前请用「选择器测试」对目标页核对匹配数再调整");
		if (plan.fields.size() > 1) {
			warnings.add("多字段按各自选择器的匹配顺序对齐输出，各列表长度不一致时以首字段清洗后长度为准");
		}
		if (plan.webhook) {
			warnings.add("Webhook 地址为占位 https://example.com/hook，请改成实际通知地址");
		}
		if (plan.export) {
			warnings.add("导出路径为 ./data/report.csv，可在导出节点修改");
		}

		FieldDef first = plan.fields.get(0);
		String cleanVar = "clean" + Character.toUpperCase(first.key().charAt(0)) + first.key().substring(1);

		record NodeSpec(String shape, String label, JSONObject props) {
		}
		List<NodeSpec> nodes = new ArrayList<>();
		nodes.add(new NodeSpec("start", "开始", props("shape", "start")));

		if (plan.dynamic) {
			JSONObject p = new JSONObject();
			p.put("render-url", plan.url);
			p.put("render-driver", "auto");
			p.put("render-wait-selector", first.selector());
			p.put("render-wait-timeout", "15000");
			p.put("render-scroll-times", "2");
			p.put("shape", "render");
			p.put("value", "浏览器渲染");
			nodes.add(new NodeSpec("render", "浏览器渲染", p));
		} else {
			JSONObject p = new JSONObject();
			p.put("url", plan.url);
			p.put("method", "GET");
			p.put("timeout", "30000");
			p.put("follow-redirect", "1");
			p.put("header-name", new JSONArray(List.of("User-Agent")));
			p.put("header-value", new JSONArray(List.of(
					"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36")));
			p.put("shape", "request");
			p.put("value", "抓取页面");
			nodes.add(new NodeSpec("request", "抓取页面", p));
		}

		JSONArray varNames = new JSONArray();
		JSONArray varValues = new JSONArray();
		for (FieldDef f : plan.fields) {
			varNames.add(f.key());
			varValues.add("attr".equals(f.type())
					? "${extract.selectors(resp.html,'" + f.selector() + "','attr','" + f.attr() + "')}"
					: "${extract.selectors(resp.html,'" + f.selector() + "','text')}");
		}
		JSONObject varProps = new JSONObject();
		varProps.put("variable-name", varNames);
		varProps.put("variable-value", varValues);
		varProps.put("shape", "variable");
		varProps.put("value", "提取" + joinLabels(plan.fields));
		nodes.add(new NodeSpec("variable", "提取" + joinLabels(plan.fields), varProps));

		JSONObject transformProps = new JSONObject();
		transformProps.put("transform-source", "${" + first.key() + "}");
		transformProps.put("transform-operations", "trim\nfilterNotBlank\ndistinct\nlimit:50");
		transformProps.put("transform-target", cleanVar);
		transformProps.put("shape", "transform");
		transformProps.put("value", "清洗去重");
		nodes.add(new NodeSpec("transform", "清洗去重", transformProps));

		JSONArray outNames = new JSONArray();
		JSONArray outValues = new JSONArray();
		for (FieldDef f : plan.fields) {
			outNames.add(f.label());
			outValues.add("${" + (f == first ? cleanVar : f.key()) + "[i]}");
		}
		JSONObject outputProps = new JSONObject();
		outputProps.put("loopVariableName", "i");
		outputProps.put("loopCount", "${list.length(" + cleanVar + ")}");
		outputProps.put("output-name", outNames);
		outputProps.put("output-value", outValues);
		outputProps.put("shape", "output");
		outputProps.put("value", "输出");
		nodes.add(new NodeSpec("output", "输出", outputProps));

		if (plan.export) {
			JSONObject p = new JSONObject();
			p.put("export-source", "${" + cleanVar + "}");
			p.put("export-format", "csv");
			p.put("export-path", "./data/report.csv");
			p.put("export-encoding", "UTF-8");
			p.put("shape", "export");
			p.put("value", "导出CSV");
			nodes.add(new NodeSpec("export", "导出CSV", p));
		}
		if (plan.webhook) {
			JSONObject p = new JSONObject();
			p.put("webhook-url", "https://example.com/hook");
			p.put("webhook-method", "POST");
			p.put("webhook-body", "{\"" + first.key() + "\":\"${" + cleanVar + "}\"}");
			p.put("webhook-headers", "Content-Type: application/json");
			p.put("webhook-timeout", "10");
			p.put("shape", "webhook");
			p.put("value", "Webhook通知");
			nodes.add(new NodeSpec("webhook", "Webhook通知", p));
		}

		StringBuilder xml = new StringBuilder("<mxGraphModel><root>");
		JSONObject rootProps = new JSONObject();
		rootProps.put("flowName", plan.flowName);
		rootProps.put("threadCount", "");
		xml.append("<mxCell id=\"0\"><JsonProperty as=\"data\">")
				.append(escText(rootProps.toJSONString())).append("</JsonProperty></mxCell>");
		xml.append("<mxCell id=\"1\" parent=\"0\"/>");
		for (int i = 0; i < nodes.size(); i++) {
			NodeSpec node = nodes.get(i);
			int id = i + 2;
			xml.append("<mxCell id=\"").append(id).append("\" value=\"").append(escAttr(node.label()))
					.append("\" style=\"").append(node.shape()).append("\" parent=\"1\" vertex=\"1\">")
					.append("<mxGeometry x=\"").append(80 + i * 160)
					.append("\" y=\"80\" width=\"24\" height=\"24\" as=\"geometry\"/>")
					.append("<JsonProperty as=\"data\">").append(escText(node.props().toJSONString()))
					.append("</JsonProperty></mxCell>");
			if (i > 0) {
				xml.append("<mxCell id=\"").append(100 + i)
						.append("\" value=\"\" parent=\"1\" source=\"").append(id - 1)
						.append("\" target=\"").append(id).append("\" edge=\"1\">")
						.append("<mxGeometry relative=\"1\" as=\"geometry\"/>")
						.append("<JsonProperty as=\"data\">")
						.append(escText("{\"value\":\"\",\"condition\":\"\"}"))
						.append("</JsonProperty></mxCell>");
			}
		}
		xml.append("</root></mxGraphModel>");

		List<Map<String, Object>> nodeList = new ArrayList<>();
		for (NodeSpec node : nodes) {
			Map<String, Object> n = new LinkedHashMap<>();
			n.put("shape", node.shape());
			n.put("label", node.label());
			nodeList.add(n);
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("mode", mode);
		result.put("flowName", plan.flowName);
		result.put("xml", xml.toString());
		result.put("nodes", nodeList);
		result.put("explanation", plan.explanation);
		result.put("warnings", warnings);
		result.put("cronSuggestion", plan.cronSuggestion == null ? "" : plan.cronSuggestion);
		return result;
	}

	private static JSONObject props(String... kv) {
		JSONObject p = new JSONObject();
		for (int i = 0; i + 1 < kv.length; i += 2) {
			p.put(kv[i], kv[i + 1]);
		}
		return p;
	}

	/** JsonProperty 文本转义（与模板一致：& < > " ' 全部转义，XML 解析后还原为 JSON 原文） */
	static String escText(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
				.replace("\"", "&quot;").replace("'", "&#x27;");
	}

	static String escAttr(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
				.replace("\"", "&quot;");
	}

	// ============================================================ 选择器修复

	/**
	 * 选择器失效修复建议（只建议不应用）：在给定 HTML 里找与 fieldHint/原选择器语义相关的
	 * 候选元素，生成候选 CSS 选择器并实测 matchCount/sample，按置信度排序。
	 * 返回 {mode, candidates:[{selector,type:"css",confidence,matchCount,sample,reason}], warnings}。
	 */
	public Map<String, Object> selectorRepair(String html, String selector, String fieldHint) {
		Map<String, Object> local = selectorRepairLocal(html, selector, fieldHint);
		if (!llmMode() || StringUtils.isBlank(html)) {
			return local;
		}
		try {
			String reply = llmClient.chat(
					"你是 CSS 选择器专家。只返回 JSON：{\"candidates\":[{\"selector\":\"CSS选择器\","
							+ "\"confidence\":0.0到1.0,\"reason\":\"理由\"}]}，最多 5 个，不要解释。",
					"原选择器（已失效）：" + StringUtils.defaultString(selector)
							+ "\n字段提示：" + StringUtils.defaultString(fieldHint)
							+ "\n本地规则候选：" + JSON.toJSONString(local.get("candidates"))
							+ "\n页面 HTML（截断）：" + truncate(html, 6000));
			JSONObject json = extractJson(reply);
			JSONArray arr = json == null ? null : json.getJSONArray("candidates");
			if (arr == null || arr.isEmpty()) {
				throw new IllegalStateException("LLM 未返回候选选择器");
			}
			Document doc = Jsoup.parse(html);
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> candidates = (List<Map<String, Object>>) local.get("candidates");
			for (int i = 0; i < arr.size(); i++) {
				JSONObject c = arr.getJSONObject(i);
				if (c == null || StringUtils.isBlank(c.getString("selector"))) {
					continue;
				}
				String sel = c.getString("selector").trim();
				// LLM 给的选择器必须在真实 DOM 上验证过才采纳，0 匹配/语法错误直接丢弃
				List<Element> matches;
				try {
					matches = doc.select(sel);
				} catch (Exception e) {
					continue;
				}
				if (matches.isEmpty()) {
					continue;
				}
				Map<String, Object> existing = null;
				for (Map<String, Object> cand : candidates) {
					if (sel.equals(cand.get("selector"))) {
						existing = cand;
						break;
					}
				}
				double llmConf = clamp(c.getDoubleValue("confidence"), 0.3, 0.95);
				if (existing != null) {
					double boosted = Math.min(0.98, Math.max((Double) existing.get("confidence"), llmConf) + 0.05);
					existing.put("confidence", round2(boosted));
					existing.put("reason", existing.get("reason") + "；LLM 亦推荐");
				} else {
					Map<String, Object> cand = new LinkedHashMap<>();
					cand.put("selector", sel);
					cand.put("type", "css");
					cand.put("confidence", round2(llmConf));
					cand.put("matchCount", matches.size());
					cand.put("sample", sampleOf(matches.get(0)));
					cand.put("reason", StringUtils.defaultIfBlank(c.getString("reason"), "LLM 推荐，已在页面 DOM 上验证可匹配"));
					candidates.add(cand);
				}
			}
			sortCandidates(candidates);
			local.put("mode", AiConfigService.MODE_LLM);
			return local;
		} catch (Exception e) {
			addWarning(local, "LLM 选择器修复失败，已回退本地规则：" + e.getMessage());
			return local;
		}
	}

	/** 本地规则选择器修复（静态可测）。 */
	public static Map<String, Object> selectorRepairLocal(String html, String selector, String fieldHint) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("mode", AiConfigService.MODE_LOCAL);
		List<Map<String, Object>> candidates = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		warnings.add("仅为修复建议，不会自动修改流程中的选择器，请确认后再应用");
		result.put("candidates", candidates);
		result.put("warnings", warnings);
		if (StringUtils.isBlank(html)) {
			warnings.add("未提供页面 HTML，无法分析候选元素");
			return result;
		}
		Document doc = Jsoup.parse(html);
		HintProfile hint = hintProfile(selector, fieldHint);

		record Scored(Element element, int score, List<String> reasons) {
		}
		List<Scored> scored = new ArrayList<>();
		for (Element el : doc.body().getAllElements()) {
			String tag = el.tagName().toLowerCase(Locale.ROOT);
			if (Set.of("body", "script", "style", "noscript", "svg", "head", "meta", "link", "br", "hr")
					.contains(tag)) {
				continue;
			}
			String ident = (el.id() + " " + el.className()).toLowerCase(Locale.ROOT);
			String text = el.ownText().trim();
			if (text.isEmpty()) {
				text = el.text().trim();
			}
			boolean attrCarrier = ("a".equals(tag) && el.hasAttr("href"))
					|| ("img".equals(tag) && el.hasAttr("src"));
			if (text.isEmpty() && !attrCarrier) {
				continue;
			}
			int score = 0;
			List<String> reasons = new ArrayList<>();
			int kwHits = 0;
			for (String kw : hint.keywords()) {
				if (ident.contains(kw)) {
					kwHits++;
				}
			}
			if (kwHits > 0) {
				score += Math.min(60, kwHits * 30);
				reasons.add("class/id 含字段关键词");
			}
			if (hint.tags().contains(tag)) {
				score += 20;
				reasons.add("标签 <" + tag + "> 与字段语义相关");
			}
			if (text.length() >= 2 && text.length() <= 120) {
				score += 15;
				reasons.add("文本长度适中");
			} else if (text.length() > 300) {
				score -= 10;
			}
			if (attrCarrier && hint.attrPreferred()) {
				score += 10;
				reasons.add("带 " + ("a".equals(tag) ? "href" : "src") + " 属性");
			}
			if (score >= 20) {
				scored.add(new Scored(el, score, reasons));
			}
		}
		if (scored.isEmpty()) {
			// 兜底：语义线索全无时，拿常见内容标签凑候选并明示低置信
			for (Element el : doc.body().select("a, h1, h2, h3, h4, li, article")) {
				if (!el.text().trim().isEmpty()) {
					scored.add(new Scored(el, 10, List.of("常见内容标签（无语义线索，低置信）")));
				}
			}
			if (!scored.isEmpty()) {
				warnings.add("未找到与字段提示语义相关的元素，候选为常见内容标签，置信度较低");
			}
		}
		scored.sort(Comparator.comparingInt(Scored::score).reversed());

		Map<String, Map<String, Object>> bySelector = new LinkedHashMap<>();
		for (Scored s : scored.subList(0, Math.min(30, scored.size()))) {
			for (String sel : candidateSelectors(s.element(), hint)) {
				List<Element> matches;
				try {
					matches = doc.select(sel);
				} catch (Exception e) {
					continue;
				}
				if (matches.isEmpty()) {
					continue;
				}
				double confidence = confidence(s.score(), matches.size(), sel, sampleOf(matches.get(0)));
				Map<String, Object> existing = bySelector.get(sel);
				if (existing != null && (Double) existing.get("confidence") >= confidence) {
					continue;
				}
				Map<String, Object> cand = new LinkedHashMap<>();
				cand.put("selector", sel);
				cand.put("type", "css");
				cand.put("confidence", round2(confidence));
				cand.put("matchCount", matches.size());
				cand.put("sample", sampleOf(matches.get(0)));
				cand.put("reason", String.join("；", s.reasons())
						+ "；匹配 " + matches.size() + " 个元素");
				bySelector.put(sel, cand);
			}
		}
		candidates.addAll(bySelector.values());
		sortCandidates(candidates);
		if (candidates.size() > 10) {
			result.put("candidates", new ArrayList<>(candidates.subList(0, 10)));
		}
		if (candidates.isEmpty()) {
			warnings.add("页面中未找到可用候选元素，请检查 HTML 是否为目标页完整源码");
		}
		return result;
	}

	private record HintProfile(List<String> keywords, Set<String> tags, boolean attrPreferred) {
	}

	/** 由字段提示 + 原选择器推导语义关键词/相关标签。 */
	private static HintProfile hintProfile(String selector, String fieldHint) {
		String hint = (StringUtils.defaultString(fieldHint) + " "
				+ StringUtils.defaultString(selector)).toLowerCase(Locale.ROOT);
		List<String> keywords = new ArrayList<>();
		Set<String> tags = new LinkedHashSet<>();
		boolean attrPreferred = false;
		if (containsAny(hint, "标题", "title", "headline")) {
			keywords.addAll(List.of("title", "headline", "subject"));
			tags.addAll(Set.of("h1", "h2", "h3", "h4", "a"));
		}
		if (containsAny(hint, "价格", "售价", "price", "amount")) {
			keywords.addAll(List.of("price", "amount", "cost", "money"));
			tags.addAll(Set.of("span", "div", "em", "strong"));
		}
		if (containsAny(hint, "链接", "网址", "link", "url", "href")) {
			keywords.addAll(List.of("link", "url", "href"));
			tags.add("a");
			attrPreferred = true;
		}
		if (containsAny(hint, "作者", "author")) {
			keywords.addAll(List.of("author", "writer", "user"));
			tags.addAll(Set.of("span", "a", "div"));
		}
		if (containsAny(hint, "日期", "时间", "date", "time")) {
			keywords.addAll(List.of("date", "time", "pub", "created"));
			tags.addAll(Set.of("time", "span", "div"));
		}
		if (containsAny(hint, "正文", "内容", "content", "body")) {
			keywords.addAll(List.of("content", "body", "article", "text"));
			tags.addAll(Set.of("article", "p", "div", "section"));
		}
		if (containsAny(hint, "名称", "name")) {
			keywords.addAll(List.of("name", "title"));
			tags.addAll(Set.of("h1", "h2", "h3", "a", "span"));
		}
		if (containsAny(hint, "图片", "封面", "image", "img", "pic")) {
			keywords.addAll(List.of("image", "img", "pic", "cover", "thumb"));
			tags.add("img");
			attrPreferred = true;
		}
		if (containsAny(hint, "摘要", "简介", "summary", "desc")) {
			keywords.addAll(List.of("summary", "desc", "abstract", "intro"));
			tags.addAll(Set.of("p", "div", "span"));
		}
		if (containsAny(hint, "销量", "sales", "sold")) {
			keywords.addAll(List.of("sales", "sold", "count"));
			tags.addAll(Set.of("span", "div", "em"));
		}
		if (containsAny(hint, "评分", "rating", "score")) {
			keywords.addAll(List.of("rating", "score", "star"));
			tags.addAll(Set.of("span", "div", "em"));
		}
		// 原选择器里的 class/id 词根也是语义线索（如 .old-title -> title）
		for (String token : StringUtils.defaultString(selector).toLowerCase(Locale.ROOT)
				.split("[^a-z0-9]+")) {
			if (token.length() >= 3 && !Set.of("div", "span", "class", "nth", "child").contains(token)) {
				keywords.add(token);
			}
		}
		if (keywords.isEmpty()) {
			keywords.addAll(List.of("title", "name", "item", "list", "content"));
			tags.addAll(Set.of("a", "h1", "h2", "h3", "li", "article"));
		}
		return new HintProfile(new ArrayList<>(new LinkedHashSet<>(keywords)), tags, attrPreferred);
	}

	/** 为元素生成候选选择器：#id / tag.class / .class / 父级限定。 */
	private static List<String> candidateSelectors(Element el, HintProfile hint) {
		List<String> out = new ArrayList<>();
		String tag = el.tagName().toLowerCase(Locale.ROOT);
		String id = el.id();
		if (isUsableIdent(id) && !looksDynamic(id)) {
			out.add("#" + id);
		}
		List<String> classes = new ArrayList<>();
		for (String cls : el.classNames()) {
			if (isUsableIdent(cls) && !looksDynamic(cls)) {
				classes.add(cls);
			}
		}
		// 含字段关键词的 class 排前面，更可能是语义类名
		classes.sort(Comparator.comparingInt(
				(String c) -> hint.keywords().stream().anyMatch(c.toLowerCase(Locale.ROOT)::contains) ? 0 : 1));
		if (!classes.isEmpty()) {
			String joined = String.join(".", classes.subList(0, Math.min(2, classes.size())));
			out.add(tag + "." + joined);
			out.add("." + classes.get(0));
			Element parent = el.parent();
			if (parent != null && !"body".equals(parent.tagName()) && !"html".equals(parent.tagName())) {
				String parentSel = null;
				if (isUsableIdent(parent.id()) && !looksDynamic(parent.id())) {
					parentSel = "#" + parent.id();
				} else {
					for (String pc : parent.classNames()) {
						if (isUsableIdent(pc) && !looksDynamic(pc)) {
							parentSel = parent.tagName().toLowerCase(Locale.ROOT) + "." + pc;
							break;
						}
					}
				}
				if (parentSel != null) {
					out.add(parentSel + " > " + tag + "." + joined);
				}
			}
		} else if (out.isEmpty()) {
			out.add(tag);
		}
		return out;
	}

	private static boolean isUsableIdent(String s) {
		return s != null && s.length() >= 2 && s.length() <= 40
				&& s.matches("[A-Za-z_-][A-Za-z0-9_-]*");
	}

	/** 像框架生成的动态 id/class（长数字串/长十六进制）不可靠，不拿来做选择器。 */
	private static boolean looksDynamic(String s) {
		return s.matches(".*\\d{5,}.*") || s.matches("[a-f0-9]{16,}");
	}

	private static double confidence(int elementScore, int matchCount, String selector, String sample) {
		double conf = 0.30 + Math.min(0.40, elementScore / 100.0 * 0.40);
		if (matchCount >= 2 && matchCount <= 100) {
			conf += 0.15;
		} else if (matchCount == 1) {
			conf += 0.08;
		} else if (matchCount > 500) {
			conf -= 0.15;
		} else if (matchCount > 100) {
			conf += 0.02;
		}
		if (sample != null && sample.length() >= 2 && sample.length() <= 80) {
			conf += 0.08;
		}
		if (selector.startsWith("#")) {
			conf += 0.04;
		} else if (selector.contains(">")) {
			conf += 0.03;
		}
		return clamp(conf, 0.05, 0.98);
	}

	private static String sampleOf(Element el) {
		String sample;
		if ("img".equals(el.tagName())) {
			sample = el.attr("src");
		} else {
			sample = el.text().trim();
			if (sample.isEmpty() && "a".equals(el.tagName())) {
				sample = el.attr("href");
			}
		}
		return truncate(sample.replaceAll("\\s+", " "), 80);
	}

	private static void sortCandidates(List<Map<String, Object>> candidates) {
		candidates.sort((a, b) -> {
			int byConf = Double.compare((Double) b.get("confidence"), (Double) a.get("confidence"));
			if (byConf != 0) {
				return byConf;
			}
			return Integer.compare((Integer) a.get("matchCount"), (Integer) b.get("matchCount"));
		});
	}

	// ============================================================ 清洗建议

	/**
	 * 数据清洗建议：分析每字段空值率/首尾空格/重复率/货币符号与千分位逗号/
	 * 日期格式不一/HTML 标签残留等，给出建议。
	 * 返回 {mode, suggestions:[{field,issue,operation,reason,confidence}], operationsText, warnings}；
	 * operationsText 只含清洗节点现有操作（trim/filterNotBlank/distinct），可一键填入 transform 节点。
	 */
	public Map<String, Object> cleaningAdvice(List<Map<String, Object>> rows) {
		Map<String, Object> local = cleaningAdviceLocal(rows);
		if (!llmMode() || rows == null || rows.isEmpty()) {
			return local;
		}
		try {
			String reply = llmClient.chat(
					"你是数据清洗专家。只返回 JSON：{\"suggestions\":[{\"field\":\"字段名\",\"issue\":\"问题\","
							+ "\"operation\":\"建议操作\",\"reason\":\"理由\",\"confidence\":0.0到1.0}]}，不要解释。",
					"样本数据（最多 20 行）：" + JSON.toJSONString(rows.subList(0, Math.min(20, rows.size())))
							+ "\n本地规则已发现：" + JSON.toJSONString(local.get("suggestions"))
							+ "\n请补充本地规则遗漏的问题，不要重复。");
			JSONObject json = extractJson(reply);
			JSONArray arr = json == null ? null : json.getJSONArray("suggestions");
			if (arr == null) {
				throw new IllegalStateException("LLM 未返回清洗建议");
			}
			Set<String> fields = new LinkedHashSet<>();
			for (Map<String, Object> row : rows) {
				if (row != null) {
					fields.addAll(row.keySet());
				}
			}
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> suggestions = (List<Map<String, Object>>) local.get("suggestions");
			Set<String> existing = new LinkedHashSet<>();
			for (Map<String, Object> s : suggestions) {
				existing.add(s.get("field") + "|" + s.get("issue"));
			}
			for (int i = 0; i < arr.size(); i++) {
				JSONObject s = arr.getJSONObject(i);
				if (s == null || !fields.contains(s.getString("field"))
						|| StringUtils.isBlank(s.getString("issue"))) {
					continue;
				}
				if (!existing.add(s.getString("field") + "|" + s.getString("issue"))) {
					continue;
				}
				suggestions.add(suggestion(s.getString("field"), s.getString("issue"),
						StringUtils.defaultIfBlank(s.getString("operation"), "人工确认后处理"),
						StringUtils.defaultIfBlank(s.getString("reason"), "LLM 建议"),
						clamp(s.getDoubleValue("confidence"), 0.3, 0.95)));
			}
			local.put("mode", AiConfigService.MODE_LLM);
			return local;
		} catch (Exception e) {
			addWarning(local, "LLM 清洗建议失败，已回退本地规则：" + e.getMessage());
			return local;
		}
	}

	/** 本地规则清洗建议（静态可测）。 */
	public static Map<String, Object> cleaningAdviceLocal(List<Map<String, Object>> rows) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("mode", AiConfigService.MODE_LOCAL);
		List<Map<String, Object>> suggestions = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		result.put("suggestions", suggestions);
		result.put("operationsText", "");
		result.put("warnings", warnings);
		if (rows == null || rows.isEmpty()) {
			warnings.add("无数据行，无法分析清洗问题");
			return result;
		}
		Set<String> fields = new LinkedHashSet<>();
		for (Map<String, Object> row : rows) {
			if (row != null) {
				fields.addAll(row.keySet());
			}
		}
		Set<String> operations = new LinkedHashSet<>();
		for (String field : fields) {
			List<String> values = new ArrayList<>();
			for (Map<String, Object> row : rows) {
				Object v = row == null ? null : row.get(field);
				values.add(v == null ? null : String.valueOf(v));
			}
			int total = values.size();
			List<String> nonBlank = new ArrayList<>();
			int blank = 0;
			int untrimmed = 0;
			for (String v : values) {
				if (v == null || v.isBlank()) {
					blank++;
				} else {
					nonBlank.add(v);
					if (!v.equals(v.trim())) {
						untrimmed++;
					}
				}
			}
			if (blank > 0) {
				double rate = (double) blank / total;
				suggestions.add(suggestion(field,
						"空值率 " + pct(rate) + "（" + blank + "/" + total + "）",
						"filterNotBlank",
						"空值会污染输出与统计，清洗节点 filterNotBlank 可过滤（若该字段允许为空请忽略）",
						clamp(0.55 + rate * 0.4, 0.55, 0.95)));
				operations.add("filterNotBlank");
			}
			if (untrimmed > 0) {
				double rate = (double) untrimmed / Math.max(1, nonBlank.size());
				suggestions.add(suggestion(field,
						"首尾空格比例 " + pct(rate) + "（" + untrimmed + " 条）",
						"trim",
						"首尾空格会影响去重、匹配与入库，清洗节点 trim 可去除",
						clamp(0.7 + rate * 0.3, 0.7, 0.98)));
				operations.add("trim");
			}
			if (nonBlank.size() >= 3) {
				long distinct = nonBlank.stream().map(String::trim).distinct().count();
				double dupRate = 1.0 - (double) distinct / nonBlank.size();
				if (dupRate >= 0.1) {
					suggestions.add(suggestion(field,
							"重复率 " + pct(dupRate) + "（" + nonBlank.size() + " 条仅 " + distinct + " 个不同值）",
							"distinct",
							"重复值占比高，清洗节点 distinct 可去重（若业务上允许重复请忽略）",
							clamp(0.5 + dupRate * 0.45, 0.5, 0.95)));
					operations.add("distinct");
				}
			}
			int currency = 0;
			int commaNumber = 0;
			int htmlTag = 0;
			int percent = 0;
			Set<String> dateFormats = new LinkedHashSet<>();
			for (String v : nonBlank) {
				String t = v.trim();
				if (t.matches(".*[¥￥$€£].*\\d.*") || t.matches("\\d[\\d,.]*\\s*(元|USD|CNY|RMB)")) {
					currency++;
				}
				if (t.matches("[¥￥$€£]?\\s*\\d{1,3}(,\\d{3})+(\\.\\d+)?")) {
					commaNumber++;
				}
				if (t.matches(".*<[^>]+>.*")) {
					htmlTag++;
				}
				if (t.matches("\\d+(\\.\\d+)?%")) {
					percent++;
				}
				String fmt = dateFormatOf(t);
				if (fmt != null) {
					dateFormats.add(fmt);
				}
			}
			if (currency > 0) {
				suggestions.add(suggestion(field,
						"数字混杂货币符号（" + currency + " 条，如带 ¥/$/元）",
						"stripCurrency（清洗节点暂不支持，需在变量表达式用正则去除符号后转数字）",
						"带货币符号的值无法直接做数值比较/排序/入库",
						0.85));
			}
			if (commaNumber > 0) {
				suggestions.add(suggestion(field,
						"数字含千分位逗号（" + commaNumber + " 条，如 1,299）",
						"stripThousandsComma（清洗节点暂不支持，需在变量表达式用正则去除逗号后转数字）",
						"千分位逗号会让数值解析失败或被当成字符串",
						0.85));
			}
			if (dateFormats.size() >= 2) {
				suggestions.add(suggestion(field,
						"日期格式不一（" + String.join(" / ", dateFormats) + "）",
						"unifyDateFormat（清洗节点暂不支持，需在变量表达式统一解析为 yyyy-MM-dd HH:mm:ss）",
						"格式不一会导致排序、比较与入库失败",
						0.8));
			}
			if (htmlTag > 0) {
				suggestions.add(suggestion(field,
						"HTML 标签残留（" + htmlTag + " 条）",
						"stripHtml（清洗节点暂不支持，提取时改用 text 类型或在变量表达式去除标签）",
						"标签残留会污染文本并可能带入脚本片段",
						0.85));
			}
			if (percent > 0 && percent == nonBlank.size()) {
				suggestions.add(suggestion(field,
						"全部为百分数字符串（" + percent + " 条，如 98%）",
						"stripPercent（清洗节点暂不支持，需在变量表达式去 % 后除以 100）",
						"百分数字符串无法直接做数值运算",
						0.7));
			}
		}
		// operationsText 固定顺序：trim 先行再过滤/去重，与模板清洗节点一致
		List<String> ordered = new ArrayList<>();
		for (String op : List.of("trim", "filterNotBlank", "distinct")) {
			if (operations.contains(op)) {
				ordered.add(op);
			}
		}
		result.put("operationsText", String.join("\n", ordered));
		if (suggestions.isEmpty()) {
			warnings.add("未发现明显数据质量问题");
		}
		return result;
	}

	private static Map<String, Object> suggestion(String field, String issue, String operation,
			String reason, double confidence) {
		Map<String, Object> s = new LinkedHashMap<>();
		s.put("field", field);
		s.put("issue", issue);
		s.put("operation", operation);
		s.put("reason", reason);
		s.put("confidence", round2(confidence));
		return s;
	}

	private static String dateFormatOf(String t) {
		if (t.matches("\\d{4}-\\d{1,2}-\\d{1,2}([ ]\\d{1,2}:\\d{2}(:\\d{2})?)?")) {
			return "yyyy-MM-dd";
		}
		if (t.matches("\\d{4}/\\d{1,2}/\\d{1,2}([ ]\\d{1,2}:\\d{2}(:\\d{2})?)?")) {
			return "yyyy/MM/dd";
		}
		if (t.matches("\\d{4}\\.\\d{1,2}\\.\\d{1,2}")) {
			return "yyyy.MM.dd";
		}
		if (t.matches("\\d{4}年\\d{1,2}月\\d{1,2}日.*")) {
			return "yyyy年MM月dd日";
		}
		if (t.matches("\\d{1,2}-\\d{1,2}([ ]\\d{1,2}:\\d{2})?")) {
			return "MM-dd";
		}
		if (t.matches("\\d{10}|\\d{13}")) {
			return "时间戳";
		}
		return null;
	}

	// ============================================================ 失败诊断

	/**
	 * 失败诊断：用现有 FailureClassifier 分类（category 非空且合法时以其为准），
	 * 给出具体修复步骤。返回 {mode, category, label, cause, steps, confidence, warnings}。
	 */
	public Map<String, Object> diagnose(String errorMessage, String category, Integer statusCode,
			String htmlSnippet) {
		Map<String, Object> local = diagnoseLocal(errorMessage, category, statusCode, htmlSnippet);
		if (!llmMode()) {
			return local;
		}
		try {
			String reply = llmClient.chat(
					"你是网页采集故障诊断专家。只返回 JSON：{\"cause\":\"原因分析\","
							+ "\"steps\":[\"修复步骤1\",\"修复步骤2\"],\"confidence\":0.0到1.0}，不要解释。",
					"失败分类：" + local.get("category") + "（" + local.get("label") + "）"
							+ "\nHTTP 状态码：" + statusCode
							+ "\n错误信息：" + truncate(StringUtils.defaultString(errorMessage), 1000)
							+ "\n页面片段：" + truncate(StringUtils.defaultString(htmlSnippet), 2000));
			JSONObject json = extractJson(reply);
			JSONArray steps = json == null ? null : json.getJSONArray("steps");
			if (json == null || StringUtils.isBlank(json.getString("cause"))
					|| steps == null || steps.isEmpty()) {
				throw new IllegalStateException("LLM 未返回有效诊断");
			}
			List<String> stepList = new ArrayList<>();
			for (int i = 0; i < steps.size() && stepList.size() < 8; i++) {
				String step = StringUtils.trimToNull(steps.getString(i));
				if (step != null) {
					stepList.add(step);
				}
			}
			if (stepList.isEmpty()) {
				throw new IllegalStateException("LLM 诊断步骤为空");
			}
			local.put("cause", json.getString("cause").trim());
			local.put("steps", stepList);
			local.put("confidence", round2(clamp(json.getDoubleValue("confidence"), 0.3, 0.95)));
			local.put("mode", AiConfigService.MODE_LLM);
			return local;
		} catch (Exception e) {
			addWarning(local, "LLM 诊断失败，已回退本地规则：" + e.getMessage());
			return local;
		}
	}

	/** 本地规则诊断（静态可测）。 */
	public static Map<String, Object> diagnoseLocal(String errorMessage, String category,
			Integer statusCode, String htmlSnippet) {
		String resolved = resolveCategory(errorMessage, category, statusCode, htmlSnippet);
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("mode", AiConfigService.MODE_LOCAL);
		result.put("category", resolved);
		result.put("label", FailureClassifier.label(resolved));
		result.put("cause", causeOf(resolved, errorMessage, statusCode));
		result.put("steps", stepsOf(resolved));
		result.put("confidence", round2(confidenceOf(resolved, category, statusCode)));
		result.put("detailedCode", FailureClassifier.detailedCode(resolved,
				StringUtils.isBlank(errorMessage) ? null : new RuntimeException(errorMessage), statusCode));
		result.put("warnings", new ArrayList<String>());
		return result;
	}

	private static String resolveCategory(String errorMessage, String category, Integer statusCode,
			String htmlSnippet) {
		String override = StringUtils.trimToEmpty(category).toUpperCase(Locale.ROOT);
		if (Set.of(FailureClassifier.LOGIN_EXPIRED, FailureClassifier.BLOCKED_RATE_LIMIT,
				FailureClassifier.SELECTOR_BROKEN, FailureClassifier.NETWORK,
				FailureClassifier.OTHER).contains(override)) {
			return override;
		}
		Throwable error = StringUtils.isBlank(errorMessage) ? null : new RuntimeException(errorMessage);
		return FailureClassifier.classify(error, statusCode, htmlSnippet);
	}

	private static double confidenceOf(String resolved, String categoryOverride, Integer statusCode) {
		if (StringUtils.isNotBlank(categoryOverride)) {
			return 0.9;
		}
		if (FailureClassifier.OTHER.equals(resolved)) {
			return 0.45;
		}
		boolean statusAgrees = statusCode != null && switch (resolved) {
			case FailureClassifier.LOGIN_EXPIRED -> statusCode == 401;
			case FailureClassifier.BLOCKED_RATE_LIMIT -> statusCode == 403 || statusCode == 429;
			case FailureClassifier.NETWORK -> statusCode == 408 || statusCode >= 502;
			default -> false;
		};
		return statusAgrees ? 0.88 : 0.78;
	}

	private static String causeOf(String category, String errorMessage, Integer statusCode) {
		String status = statusCode == null ? "" : "（HTTP " + statusCode + "）";
		return switch (category) {
			case FailureClassifier.LOGIN_EXPIRED ->
					"登录态失效" + status + "：Cookie/Session 已过期或被登出，目标页返回登录提示而非数据页";
			case FailureClassifier.BLOCKED_RATE_LIMIT ->
					"被目标站封禁或限流" + status + "：请求频率/并发过高、IP 或账号被风控，页面出现验证码或频繁提示";
			case FailureClassifier.SELECTOR_BROKEN ->
					"选择器失效：目标页结构或 class/id 已变更，原 CSS/XPath 匹配不到元素（或匹配到空内容）";
			case FailureClassifier.NETWORK ->
					"网络问题" + status + "：连接超时/被重置、DNS 或 SSL 失败，或目标站网关异常";
			default -> "未能自动归因" + status + "：错误信息"
					+ (StringUtils.isBlank(errorMessage) ? "为空" : "「" + truncate(errorMessage, 120) + "」")
					+ "未命中已知失败模式，需结合失败快照与日志人工定位";
		};
	}

	private static List<String> stepsOf(String category) {
		return switch (category) {
			case FailureClassifier.LOGIN_EXPIRED -> List.of(
					"在凭据库更新该站点的 Cookie/登录态（重新登录后复制最新 Cookie），确认凭据未过期且绑定了本流程",
					"用「选择器测试」带凭据试抓目标页，确认返回的是数据页而不是登录页",
					"若站点有探活地址，在凭据上配置 probe_url/probe_keyword 以便提前发现登录失效",
					"缩短单次运行间隔或减少并发，避免同一账号多处登录互相踢下线");
			case FailureClassifier.BLOCKED_RATE_LIMIT -> List.of(
					"降低抓取频率与并发：调大节点间隔、减小 threadCount，避开整点集中请求",
					"更换代理 IP 或账号（代理池轮换），并确认 User-Agent/请求头与真实浏览器一致",
					"等待限流解除后再重试（429 看 Retry-After），不要立即高频重试加重封禁",
					"若页面出现验证码：该页需人工过验证或改用已登录凭据，程序不要尝试绕过验证码");
			case FailureClassifier.SELECTOR_BROKEN -> List.of(
					"打开失败快照与目标页当前源码对照，确认目标元素的 class/id/层级是否已变更",
					"用「AI 选择器修复」或「选择器测试」对当前 HTML 找候选选择器，确认匹配数与样例正确后再改流程",
					"优先用语义化 class/id 或属性选择器，避免 nth-child 等易碎的层级定位",
					"改完先单节点调试/试跑验证，再恢复定时调度；可开启选择器健康检查提前告警");
			case FailureClassifier.NETWORK -> List.of(
					"确认目标站可达：本机 curl/浏览器访问同一 URL，排查 DNS、SSL 证书与代理配置",
					"调大请求节点 timeout 并开启重试（retry-count），对 502/503/504 做退避重试",
					"若走代理，检查代理池健康状态，剔除失效代理后重试",
					"目标站持续 5xx 时降低频率等待恢复，并用告警规则关注失败率");
			default -> List.of(
					"查看执行记录的失败快照与完整日志，定位第一个报错的节点与异常堆栈",
					"在编辑器里单节点调试该节点，确认上游变量是否正确产出（变量不存在多为上游失败）",
					"核对节点必填属性与表达式配置（URL、选择器、变量名）是否完整合法",
					"仍无法定位时，带上错误信息、状态码与页面片段再做一次 AI 诊断或人工排查");
		};
	}

	// ============================================================ 通用工具

	/** 从 LLM 回复里提取 JSON 对象（容忍代码围栏与前后杂文）；失败返回 null。 */
	static JSONObject extractJson(String text) {
		if (StringUtils.isBlank(text)) {
			return null;
		}
		int start = text.indexOf('{');
		int end = text.lastIndexOf('}');
		if (start < 0 || end <= start) {
			return null;
		}
		try {
			return JSON.parseObject(text.substring(start, end + 1));
		} catch (Exception e) {
			return null;
		}
	}

	@SuppressWarnings("unchecked")
	private static void addWarning(Map<String, Object> result, String warning) {
		Object warnings = result.get("warnings");
		if (warnings instanceof List) {
			((List<String>) warnings).add(warning);
		} else {
			result.put("warnings", new ArrayList<>(List.of(warning)));
		}
	}

	static boolean containsAny(String text, String... keywords) {
		for (String kw : keywords) {
			if (text.contains(kw)) {
				return true;
			}
		}
		return false;
	}

	static boolean containsKeyword(String lowerText, String keyword) {
		return keywordIndex(lowerText, keyword) >= 0;
	}

	/** 英文关键词按词边界匹配（避免 date 命中 update），中文直接子串。 */
	static int keywordIndex(String lowerText, String keyword) {
		String kw = keyword.toLowerCase(Locale.ROOT);
		if (kw.matches("[a-z0-9]+")) {
			Matcher m = Pattern.compile("\\b" + Pattern.quote(kw) + "\\b").matcher(lowerText);
			return m.find() ? m.start() : -1;
		}
		return lowerText.indexOf(kw);
	}

	static String truncate(String s, int max) {
		if (s == null) {
			return "";
		}
		return s.length() <= max ? s : s.substring(0, max) + "…";
	}

	static double clamp(double v, double min, double max) {
		return Math.max(min, Math.min(max, v));
	}

	static double round2(double v) {
		return Math.round(v * 100.0) / 100.0;
	}

	private static String pct(double rate) {
		return Math.round(rate * 100) + "%";
	}
}
