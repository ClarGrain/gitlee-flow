package org.gitlee.flow.core.executor.shape;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.ExpressionEngine;
import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.ai.AiConfigService;
import org.gitlee.flow.core.ai.LlmClient;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.Shape;
import org.springframework.stereotype.Component;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

/**
 * AI 处理节点（shape=ai）：对上游文本做分类 / 摘要 / 结构化提取。
 * 配置了 LLM（AiConfigService.mode()="llm"）时走 LlmClient，失败自动回退本地规则；
 * 未配置时纯本地规则（关键词分类、取前 N 句摘要、正则提取），离线可用、不假装调了大模型。
 *
 * 节点属性：
 *   ai-mode       classify（分类）/ summarize（摘要）/ extract（提取），默认 classify
 *   ai-source     表达式，求值为文本/集合/Map，如 ${titles} 或 ${resp.html}
 *   ai-prompt     补充指令（LLM 时拼进提示词；本地摘要可写「3句」指定句数）
 *   ai-categories 分类类别，逗号分隔，如 科技,体育,财经（classify 用；无命中归「其他」）
 *   ai-fields     提取字段，逗号分隔，如 邮箱,电话,金额（extract 用；空=自动识别常见类型）
 *   ai-target     结果变量名，默认 ai-result（同时写 aiResult 别名）
 * 结果类型：classify/summarize 为 String，extract 为 Map&lt;字段, 值&gt;。
 */
@Component
public class AiExecutor implements ShapeExecutor {

	public static final String MODE = "ai-mode";
	public static final String SOURCE = "ai-source";
	public static final String PROMPT = "ai-prompt";
	public static final String CATEGORIES = "ai-categories";
	public static final String FIELDS = "ai-fields";
	public static final String TARGET = "ai-target";
	public static final String DEFAULT_TARGET = "ai-result";

	public static final String MODE_CLASSIFY = "classify";
	public static final String MODE_SUMMARIZE = "summarize";
	public static final String MODE_EXTRACT = "extract";

	private final ExpressionEngine engine;
	private final AiConfigService configService;
	private final LlmClient llmClient;

	public AiExecutor(ExpressionEngine engine, AiConfigService configService, LlmClient llmClient) {
		this.engine = engine;
		this.configService = configService;
		this.llmClient = llmClient;
	}

	@Override
	public String supportShape() {
		return "ai";
	}

	@Override
	public Shape shape() {
		Shape shape = new Shape();
		shape.setName("ai");
		shape.setTitle("AI 处理");
		shape.setLabel("AI 处理");
		shape.setImage("data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAYAAABzenr0AAABdklEQVR4nMWX2VbCMBCG81wiisgOPpL7votaFVRcnggVd9w3lIcYm4lomtOLZkbNf85//X1NMk0rhJGhWBuGYx/Yke53GMW2YCzegvH4G3ai5xUmsS8w1Sv7DNN+ZxJP2NnEI8z1yT7AvN+F5D12MXkHJu87g11t+Gv4Ur/sLSz7dQpfScne/Ei4gJc7Aq7g5VQTVtNNEC7ha+lrJeAKjgIcuB4KfD1zBYLz5KaALdxTAvRl10OBe5lLEJw910OBb2R9Ac6BCwrYwzezF0qAetr1UOAowBk1PRT4Vu4cBGfOgwL28IoSiDbn3ITBK7kzEFHnnJsweDWPAtHm/DcETHg1fwqC827XE3XPdfi2FOBcLKaALXyn0FAC1FtNDwWOApwrVQ8Fvls4AcG5z4MC9vBaEQXoHxN6KPBa8RgEFS733BwzW/ieFKDCvRABW/h+6UgJUD8mqMvegaOAS/hBqa7+DZzCZVzADwfqwf9Dp3A9/7bsX/kEWmvw+L0lDJcAAAAASUVORK5CYII=");
		return shape;
	}

	@Override
	public void execute(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
		String sourceExpr = node.getStringJsonValue(SOURCE);
		if (StringUtils.isBlank(sourceExpr)) {
			throw new IllegalArgumentException("AI 节点未配置 ai-source");
		}
		String mode = StringUtils.defaultIfBlank(node.getStringJsonValue(MODE), MODE_CLASSIFY)
				.trim().toLowerCase(Locale.ROOT);
		if (!List.of(MODE_CLASSIFY, MODE_SUMMARIZE, MODE_EXTRACT).contains(mode)) {
			throw new IllegalArgumentException("AI 节点 ai-mode 只支持 classify/summarize/extract，当前：" + mode);
		}
		String prompt = StringUtils.trimToEmpty(node.getStringJsonValue(PROMPT));
		List<String> categories = splitList(node.getStringJsonValue(CATEGORIES));
		List<String> fields = splitList(node.getStringJsonValue(FIELDS));
		String text = toText(engine.execute(sourceExpr, variables));

		Object result;
		String usedMode = AiConfigService.MODE_LOCAL;
		if (configService != null && llmClient != null && configService.llmAvailable()) {
			try {
				result = executeLlm(mode, text, prompt, categories, fields);
				usedMode = AiConfigService.MODE_LLM;
			} catch (Exception e) {
				context.info("AI 节点 LLM 调用失败，回退本地规则：{}", e.getMessage());
				result = executeLocal(mode, text, prompt, categories, fields);
			}
		} else {
			result = executeLocal(mode, text, prompt, categories, fields);
		}
		String target = StringUtils.defaultIfBlank(node.getStringJsonValue(TARGET), DEFAULT_TARGET).trim();
		variables.put(target, result);
		variables.put("aiResult", result);
		context.debug("AI 处理 mode={}（{}）-> {}，结果={}", mode, usedMode, target, result);
	}

	private Object executeLlm(String mode, String text, String prompt,
			List<String> categories, List<String> fields) {
		String extra = prompt.isEmpty() ? "" : "\n补充指令：" + prompt;
		return switch (mode) {
			case MODE_CLASSIFY -> {
				if (categories.isEmpty()) {
					throw new IllegalArgumentException("classify 模式未配置 ai-categories");
				}
				String reply = llmClient.chat(
						"你是文本分类器。只能从给定类别中选一个，只返回类别名本身，不要解释；都不符合返回「其他」。",
						"类别：" + String.join("、", categories) + extra + "\n文本：\n" + truncate(text, 4000));
				String category = reply.trim();
				// 模型返回必须落在类别表内（或「其他」），否则视为失败回退本地
				if (!categories.contains(category) && !"其他".equals(category)) {
					throw new IllegalStateException("LLM 返回的类别不在类别表中：" + truncate(category, 50));
				}
				yield category;
			}
			case MODE_SUMMARIZE -> llmClient.chat(
					"你是摘要助手。用简洁中文概括文本要点，不要编造原文没有的信息。",
					(prompt.isEmpty() ? "请用不超过 3 句话摘要以下文本：" : prompt) + "\n" + truncate(text, 6000));
			case MODE_EXTRACT -> {
				List<String> wanted = fields.isEmpty()
						? List.of("邮箱", "电话", "网址", "日期", "金额") : fields;
				String reply = llmClient.chat(
						"你是信息提取器。只返回 JSON 对象，键为给定字段，值为提取到的字符串，找不到填空字符串，不要解释。",
						"字段：" + String.join("、", wanted) + extra + "\n文本：\n" + truncate(text, 6000));
				JSONObject json = extractJson(reply);
				if (json == null) {
					throw new IllegalStateException("LLM 提取结果不是 JSON 对象");
				}
				Map<String, Object> out = new LinkedHashMap<>();
				for (String field : wanted) {
					out.put(field, StringUtils.defaultString(json.getString(field)));
				}
				yield out;
			}
			default -> throw new IllegalArgumentException("未知 ai-mode：" + mode);
		};
	}

	/** 本地规则执行（静态可测）。 */
	public static Object executeLocal(String mode, String text, String prompt,
			List<String> categories, List<String> fields) {
		return switch (StringUtils.defaultIfBlank(mode, MODE_CLASSIFY).trim().toLowerCase(Locale.ROOT)) {
			case MODE_SUMMARIZE -> summarizeLocal(text, prompt);
			case MODE_EXTRACT -> extractLocal(text, fields);
			default -> classifyLocal(text, categories);
		};
	}

	// ------------------------------------------------------------ 本地分类

	/** 常见类别的关键词表（类别名命中词典时用词典打分，否则只按类别名本身匹配） */
	private static final Map<String, List<String>> CATEGORY_KEYWORDS = Map.ofEntries(
			Map.entry("科技", List.of("科技", "手机", "芯片", "软件", "互联网", "人工智能", "AI", "电脑", "数码", "算法", "机器人", "5G")),
			Map.entry("体育", List.of("体育", "比赛", "足球", "篮球", "冠军", "联赛", "运动员", "进球", "奥运", "球队")),
			Map.entry("财经", List.of("财经", "股票", "基金", "市场", "银行", "投资", "经济", "股价", "上市", "金融")),
			Map.entry("娱乐", List.of("娱乐", "电影", "明星", "综艺", "电视剧", "演唱会", "票房", "演员")),
			Map.entry("健康", List.of("健康", "医疗", "医院", "疾病", "医生", "疫苗", "养生", "药物")),
			Map.entry("医疗", List.of("医疗", "医院", "疾病", "医生", "疫苗", "药物", "患者", "手术")),
			Map.entry("教育", List.of("教育", "学校", "学生", "考试", "高考", "大学", "老师", "课程")),
			Map.entry("汽车", List.of("汽车", "新能源车", "电动车", "车型", "驾驶", "车企", "续航")),
			Map.entry("房产", List.of("房产", "房价", "楼盘", "购房", "地产", "二手房", "房贷")),
			Map.entry("美食", List.of("美食", "餐厅", "菜谱", "好吃", "小吃", "火锅", "厨师")),
			Map.entry("旅游", List.of("旅游", "景点", "旅行", "酒店", "机票", "游客", "度假")),
			Map.entry("军事", List.of("军事", "军队", "导弹", "战机", "国防", "士兵", "演习")),
			Map.entry("政治", List.of("政治", "政府", "政策", "会议", "领导", "选举", "外交")),
			Map.entry("游戏", List.of("游戏", "玩家", "电竞", "手游", "主机", "副本", "装备")),
			Map.entry("时尚", List.of("时尚", "穿搭", "美妆", "潮流", "品牌", "秀场", "口红")));

	/** 关键词匹配分类：类别名本身命中权重最高，词典词次之；无命中归「其他」。 */
	public static String classifyLocal(String text, List<String> categories) {
		if (categories == null || categories.isEmpty()) {
			return "其他";
		}
		String content = StringUtils.defaultString(text);
		String lower = content.toLowerCase(Locale.ROOT);
		String best = null;
		int bestScore = 0;
		for (String category : categories) {
			if (StringUtils.isBlank(category)) {
				continue;
			}
			String cat = category.trim();
			int score = 0;
			if (lower.contains(cat.toLowerCase(Locale.ROOT))) {
				score += 3;
			}
			for (String kw : CATEGORY_KEYWORDS.getOrDefault(cat, List.of())) {
				if (!kw.equals(cat) && lower.contains(kw.toLowerCase(Locale.ROOT))) {
					score += 1;
				}
			}
			if (score > bestScore) {
				bestScore = score;
				best = cat;
			}
		}
		return best == null ? "其他" : best;
	}

	// ------------------------------------------------------------ 本地摘要

	/** 取前 N 句摘要（prompt 写「N句」可指定，默认 3 句，上限 300 字截断）。 */
	public static String summarizeLocal(String text, String prompt) {
		String content = StringUtils.defaultString(text).replaceAll("\\s+", " ").trim();
		if (content.isEmpty()) {
			return "";
		}
		int sentencesWanted = 3;
		Matcher m = Pattern.compile("(\\d+)\\s*句").matcher(StringUtils.defaultString(prompt));
		if (m.find()) {
			sentencesWanted = Math.max(1, Math.min(10, Integer.parseInt(m.group(1))));
		}
		List<String> sentences = new ArrayList<>();
		Matcher sm = Pattern.compile("[^。！？!?；;\\n]+[。！？!?；;]?").matcher(content);
		while (sm.find()) {
			String sentence = sm.group().trim();
			if (!sentence.isEmpty()) {
				sentences.add(sentence);
			}
		}
		String summary = sentences.isEmpty()
				? content
				: String.join("", sentences.subList(0, Math.min(sentencesWanted, sentences.size())));
		return summary.length() <= 300 ? summary : summary.substring(0, 300) + "…";
	}

	// ------------------------------------------------------------ 本地提取

	private static final Pattern EMAIL_PATTERN =
			Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
	private static final Pattern PHONE_PATTERN =
			Pattern.compile("(?:\\+?86[- ]?)?1[3-9]\\d{9}|\\d{3,4}-\\d{7,8}");
	private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s，。；、\"'<>）)】\\]]+");
	private static final Pattern DATE_PATTERN = Pattern.compile(
			"\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}日?(?:\\s+\\d{1,2}:\\d{2}(?::\\d{2})?)?");
	private static final Pattern AMOUNT_PATTERN = Pattern.compile(
			"[¥￥$€£]\\s*\\d[\\d,]*(?:\\.\\d+)?|\\d[\\d,]*(?:\\.\\d+)?\\s*(?:元|万元|美元|USD|CNY)");

	/**
	 * 正则提取：已知字段（邮箱/电话/网址/日期/金额等）按类型正则抽取；
	 * 自定义字段在文本中找「字段:值」；找不到填空字符串。
	 * fields 为空时自动识别邮箱/电话/网址/日期/金额五类（只保留命中的）。
	 */
	public static Map<String, Object> extractLocal(String text, List<String> fields) {
		String content = StringUtils.defaultString(text);
		Map<String, Object> out = new LinkedHashMap<>();
		if (fields == null || fields.isEmpty()) {
			putIfFound(out, "邮箱", firstMatch(EMAIL_PATTERN, content));
			putIfFound(out, "电话", firstMatch(PHONE_PATTERN, content));
			putIfFound(out, "网址", firstMatch(URL_PATTERN, content));
			putIfFound(out, "日期", firstMatch(DATE_PATTERN, content));
			putIfFound(out, "金额", firstMatch(AMOUNT_PATTERN, content));
			return out;
		}
		for (String field : fields) {
			if (StringUtils.isBlank(field)) {
				continue;
			}
			String name = field.trim();
			String value = switch (fieldType(name)) {
				case "email" -> firstMatch(EMAIL_PATTERN, content);
				case "phone" -> firstMatch(PHONE_PATTERN, content);
				case "url" -> firstMatch(URL_PATTERN, content);
				case "date" -> firstMatch(DATE_PATTERN, content);
				case "amount" -> firstMatch(AMOUNT_PATTERN, content);
				default -> labelledValue(content, name);
			};
			out.put(name, value == null ? "" : value);
		}
		return out;
	}

	private static String fieldType(String field) {
		String f = field.toLowerCase(Locale.ROOT);
		if (f.contains("邮箱") || f.contains("email") || f.contains("mail")) {
			return "email";
		}
		if (f.contains("电话") || f.contains("手机") || f.contains("phone") || f.contains("tel")) {
			return "phone";
		}
		if (f.contains("网址") || f.contains("链接") || f.contains("url") || f.contains("link")) {
			return "url";
		}
		if (f.contains("日期") || f.contains("时间") || f.contains("date") || f.contains("time")) {
			return "date";
		}
		if (f.contains("金额") || f.contains("价格") || f.contains("amount") || f.contains("price")) {
			return "amount";
		}
		return "label";
	}

	/** 在文本中找「字段:值 / 字段：值 / 字段=值」，值取到行尾或分隔符为止。 */
	private static String labelledValue(String content, String field) {
		Matcher m = Pattern.compile(Pattern.quote(field) + "\\s*[:：=]\\s*([^\\n,，;；]+)")
				.matcher(content);
		return m.find() ? m.group(1).trim() : null;
	}

	private static String firstMatch(Pattern pattern, String content) {
		Matcher m = pattern.matcher(content);
		return m.find() ? m.group().trim() : null;
	}

	private static void putIfFound(Map<String, Object> out, String field, String value) {
		if (value != null) {
			out.put(field, value);
		}
	}

	// ------------------------------------------------------------ 工具

	/** 上游值转文本：集合/数组逐行、Map 按「键: 值」逐行、其余 String.valueOf；null 为空串。 */
	static String toText(Object value) {
		if (value == null) {
			return "";
		}
		if (value instanceof Collection<?> collection) {
			List<String> lines = new ArrayList<>();
			for (Object item : collection) {
				lines.add(toText(item));
			}
			return String.join("\n", lines);
		}
		if (value.getClass().isArray()) {
			List<String> lines = new ArrayList<>();
			for (int i = 0; i < Array.getLength(value); i++) {
				lines.add(toText(Array.get(value, i)));
			}
			return String.join("\n", lines);
		}
		if (value instanceof Map<?, ?> map) {
			List<String> lines = new ArrayList<>();
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				lines.add(entry.getKey() + ": " + toText(entry.getValue()));
			}
			return String.join("\n", lines);
		}
		return String.valueOf(value);
	}

	static List<String> splitList(String text) {
		List<String> out = new ArrayList<>();
		if (StringUtils.isBlank(text)) {
			return out;
		}
		for (String part : text.split("[,，、;；\\n]")) {
			String trimmed = part.trim();
			if (!trimmed.isEmpty()) {
				out.add(trimmed);
			}
		}
		return out;
	}

	private static JSONObject extractJson(String text) {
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

	private static String truncate(String s, int max) {
		return s.length() <= max ? s : s.substring(0, max) + "…";
	}
}
