package org.gitlee.flow.core.ai;

import java.io.StringReader;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.xml.parsers.DocumentBuilderFactory;

import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.executor.shape.AiExecutor;
import org.gitlee.flow.core.model.AiConfig;
import org.gitlee.flow.core.service.CredentialCrypto;
import org.gitlee.flow.core.service.FailureClassifier;
import org.gitlee.flow.model.GitleeNode;
import org.jsoup.Jsoup;
import org.w3c.dom.Document;
import org.xml.sax.InputSource;

/**
 * AI 后端核心离线测试（本地规则路径 + 配置判定 + LLM 响应解析），main+断言运行：
 * java -cp <core-classes:test-classes:deps> org.gitlee.flow.core.ai.AiServiceTest
 */
public class AiServiceTest {
	static void eq(Object a, Object b, String m) {
		if (!Objects.equals(a, b)) throw new AssertionError(m + " expect=" + b + " actual=" + a);
	}
	static void ok(boolean c, String m) {
		if (!c) throw new AssertionError(m);
	}
	@SuppressWarnings("unchecked")
	static List<Map<String, Object>> list(Map<String, Object> r, String key) {
		return (List<Map<String, Object>>) r.get(key);
	}

	public static void main(String[] args) throws Exception {
		AiService ai = new AiService(null, null); // 无配置 => 本地规则
		testGenerateFlow(ai);
		testGenerateFlowDynamicWebhook(ai);
		testSelectorRepair(ai);
		testCleaningAdvice(ai);
		testDiagnose(ai);
		testAiNodeLocal();
		testAiNodeExecute();
		testConfigModeAndView();
		testLlmClientParsing();
		System.out.println("AiServiceTest: ALL PASS");
	}

	/** 生成流程：URL/字段/定时/导出识别，XML 可解析且含 extract.selectors 与节点链。 */
	static void testGenerateFlow(AiService ai) throws Exception {
		Map<String, Object> r = ai.generateFlow(
				"抓取 https://example.com/news 的新闻标题和链接、作者、发布时间，每天9点运行，导出CSV");
		eq(r.get("mode"), "local", "mode local");
		eq(r.get("flowName"), "新闻列表采集", "flowName");
		eq(r.get("cronSuggestion"), "0 0 9 * * ?", "cron daily 9");
		String xml = String.valueOf(r.get("xml"));
		ok(xml.contains("https://example.com/news"), "xml contains url");
		ok(xml.contains("extract.selectors(resp.html"), "xml contains extract.selectors");
		ok(xml.contains("&#x27;attr&#x27;,&#x27;href&#x27;"), "links attr href");
		ok(xml.contains("cleanTitles"), "transform cleanTitles");
		ok(xml.contains("list.length(cleanTitles)"), "output loop over cleanTitles");
		List<String> shapes = list(r, "nodes").stream().map(n -> String.valueOf(n.get("shape"))).toList();
		eq(shapes, List.of("start", "request", "variable", "transform", "output", "export"),
				"node shapes with export, no webhook");
		// XML 必须可被标准解析器解析，JsonProperty 还原后是 JSON
		Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
				.parse(new InputSource(new StringReader(xml)));
		String rootJson = doc.getElementsByTagName("JsonProperty").item(0).getTextContent();
		ok(rootJson.contains("\"flowName\":\"新闻列表采集\""), "root JsonProperty flowName: " + rootJson);
		ok(!list(r, "warnings").isEmpty() || r.get("warnings") != null, "warnings present");
		System.out.println("generateFlow ok: " + shapes + " cron=" + r.get("cronSuggestion"));
	}

	/** 动态页 -> render 节点；通知 -> webhook；价格字段；每30分钟 cron。 */
	static void testGenerateFlowDynamicWebhook(AiService ai) {
		Map<String, Object> r = ai.generateFlow(
				"监控 https://shop.example.com/list 这个 JS 动态渲染的商品页价格和销量，每30分钟跑一次，价格变化发通知");
		eq(r.get("cronSuggestion"), "0 0/30 * * * ?", "cron every 30min");
		String xml = String.valueOf(r.get("xml"));
		ok(xml.contains("render-url"), "render node for dynamic page");
		ok(xml.contains("webhook-url"), "webhook node for notify");
		ok(xml.contains(".price"), "price selector");
		List<String> shapes = list(r, "nodes").stream().map(n -> String.valueOf(n.get("shape"))).toList();
		ok(shapes.contains("render") && shapes.contains("webhook") && !shapes.contains("request"),
				"render+webhook shapes: " + shapes);
		// 无 URL/无字段兜底
		Map<String, Object> fallback = ai.generateFlow("帮我抓点东西");
		ok(String.valueOf(fallback.get("xml")).contains("https://example.com/"), "placeholder url");
		ok(String.valueOf(fallback.get("warnings")).contains("未找到 URL"), "warn missing url");
		System.out.println("generateFlowDynamic ok: " + shapes);
	}

	/** 选择器修复：候选命中真实元素，top 候选能选到标题文本。 */
	static void testSelectorRepair(AiService ai) {
		String html = "<html><body><ul class='news-list'>"
				+ "<li class='news-item'><h3 class='news-title'><a href='/a1'>第一条新闻标题</a></h3>"
				+ "<span class='news-date'>2026-12-26</span></li>"
				+ "<li class='news-item'><h3 class='news-title'><a href='/a2'>第二条新闻标题</a></h3>"
				+ "<span class='news-date'>2026-12-25</span></li>"
				+ "<li class='news-item'><h3 class='news-title'><a href='/a3'>第三条新闻标题</a></h3>"
				+ "<span class='news-date'>2026-12-24</span></li>"
				+ "</ul><div class='footer'>页脚</div></body></html>";
		Map<String, Object> r = ai.selectorRepair(html, ".old-title a", "标题");
		eq(r.get("mode"), "local", "repair mode local");
		List<Map<String, Object>> candidates = list(r, "candidates");
		ok(!candidates.isEmpty(), "candidates not empty");
		Map<String, Object> top = candidates.get(0);
		ok(String.valueOf(top.get("selector")).contains("news-title")
				|| String.valueOf(top.get("selector")).contains("news-item"),
				"top selector hits title area: " + top);
		eq(top.get("type"), "css", "candidate type css");
		ok((Integer) top.get("matchCount") >= 1, "top matchCount >= 1");
		ok(String.valueOf(top.get("sample")).contains("新闻标题"), "top sample is title text: " + top);
		ok((Double) top.get("confidence") > 0.5, "top confidence > 0.5: " + top);
		// 每个候选都必须能在 DOM 上真实匹配，matchCount 与实测一致
		for (Map<String, Object> c : candidates) {
			int actual = Jsoup.parse(html).select(String.valueOf(c.get("selector"))).size();
			eq(c.get("matchCount"), actual, "matchCount verified for " + c.get("selector"));
		}
		System.out.println("selectorRepair ok: top=" + top);
	}

	/** 清洗建议：空值/空格/重复/货币/日期格式/HTML 残留都被发现，operationsText 只含现有操作。 */
	static void testCleaningAdvice(AiService ai) {
		List<Map<String, Object>> rows = List.of(
				row("title", " 新闻一 ", "price", "¥1,299.00", "date", "2026-12-26"),
				row("title", "新闻一", "price", "¥1,299.00", "date", "2026/12/26"),
				row("title", "", "price", "¥899", "date", "2026年12月26日"),
				row("title", "新闻二", "price", null, "date", "2026-12-25"),
				row("title", "<b>新闻三</b>", "price", "¥100", "date", "2026-12-24"));
		Map<String, Object> r = ai.cleaningAdvice(rows);
		eq(r.get("mode"), "local", "cleaning mode local");
		String all = String.valueOf(r.get("suggestions"));
		ok(all.contains("trim"), "suggest trim: " + all);
		ok(all.contains("filterNotBlank"), "suggest filterNotBlank");
		ok(all.contains("distinct"), "suggest distinct (title dup)");
		ok(all.contains("货币符号"), "suggest currency issue");
		ok(all.contains("千分位逗号"), "suggest thousands comma issue");
		ok(all.contains("日期格式不一"), "suggest date format issue");
		ok(all.contains("HTML 标签残留"), "suggest html residue issue");
		String ops = String.valueOf(r.get("operationsText"));
		for (String line : ops.split("\n")) {
			ok(List.of("trim", "filterNotBlank", "distinct").contains(line),
					"operationsText only existing ops, got: " + line);
		}
		ok(ops.contains("trim") && ops.contains("filterNotBlank"), "operationsText has trim+filterNotBlank: " + ops);
		System.out.println("cleaningAdvice ok: ops=" + ops.replace("\n", ",")
				+ " suggestions=" + list(r, "suggestions").size());
	}

	static Map<String, Object> row(Object... kv) {
		Map<String, Object> row = new LinkedHashMap<>();
		for (int i = 0; i + 1 < kv.length; i += 2) {
			row.put(String.valueOf(kv[i]), kv[i + 1]);
		}
		return row;
	}

	/** 诊断分类：验证码/403、选择器、登录、网络、category 覆盖。 */
	static void testDiagnose(AiService ai) {
		Map<String, Object> blocked = ai.diagnose("HTTP 403 Forbidden", null, 403,
				"<html>请输入验证码后继续访问</html>");
		eq(blocked.get("category"), FailureClassifier.BLOCKED_RATE_LIMIT, "captcha -> blocked");
		eq(blocked.get("mode"), "local", "diagnose mode local");
		ok(!((List<?>) blocked.get("steps")).isEmpty(), "blocked steps");
		eq(ai.diagnose("selector .title matched 0 elements, element not found", null, 200, "")
				.get("category"), FailureClassifier.SELECTOR_BROKEN, "selector -> broken");
		eq(ai.diagnose("session expired, please login", null, 401, "")
				.get("category"), FailureClassifier.LOGIN_EXPIRED, "login expired");
		eq(ai.diagnose("ConnectException: connection timed out", null, null, "")
				.get("category"), FailureClassifier.NETWORK, "timeout -> network");
		eq(ai.diagnose("whatever", "NETWORK", 200, "").get("category"),
				FailureClassifier.NETWORK, "category override wins");
		Map<String, Object> other = ai.diagnose("something weird happened", null, 200, "");
		eq(other.get("category"), FailureClassifier.OTHER, "unknown -> other");
		ok((Double) other.get("confidence") < (Double) blocked.get("confidence"),
				"other confidence lower");
		System.out.println("diagnose ok: blocked=" + blocked.get("label")
				+ " conf=" + blocked.get("confidence"));
	}

	/** AI 节点本地规则：分类/摘要/提取。 */
	static void testAiNodeLocal() {
		eq(AiExecutor.classifyLocal("国产芯片发布，手机厂商纷纷搭载新处理器",
				List.of("科技", "体育", "财经")), "科技", "classify tech");
		eq(AiExecutor.classifyLocal("昨晚足球联赛决赛，球队最后一分钟进球夺冠",
				List.of("科技", "体育", "财经")), "体育", "classify sports");
		eq(AiExecutor.classifyLocal("今天天气不错，适合散步",
				List.of("科技", "体育", "财经")), "其他", "classify no hit -> 其他");

		String summary = AiExecutor.summarizeLocal(
				"第一句话讲背景。第二句话讲进展。第三句话讲结果。第四句话不该出现。", null);
		ok(summary.contains("第一句") && summary.contains("第三句") && !summary.contains("第四句"),
				"summarize first 3 sentences: " + summary);
		String one = AiExecutor.summarizeLocal("第一句。第二句。第三句。", "只要1句");
		eq(one, "第一句。", "summarize prompt sentence count");

		Map<String, Object> extracted = AiExecutor.extractLocal(
				"联系人邮箱 zhang@example.com，电话 13800138000，官网 https://example.com/about，"
						+ "活动日期 2026-12-26，票价 ¥299.00，负责人: 张三，城市：上海",
				List.of("邮箱", "电话", "网址", "日期", "金额", "负责人", "城市", "不存在字段"));
		eq(extracted.get("邮箱"), "zhang@example.com", "extract email");
		eq(extracted.get("电话"), "13800138000", "extract phone");
		eq(extracted.get("网址"), "https://example.com/about", "extract url");
		eq(extracted.get("日期"), "2026-12-26", "extract date");
		eq(extracted.get("金额"), "¥299.00", "extract amount");
		eq(extracted.get("负责人"), "张三", "extract labelled 负责人");
		eq(extracted.get("城市"), "上海", "extract labelled 城市");
		eq(extracted.get("不存在字段"), "", "extract missing -> empty");
		System.out.println("aiNodeLocal ok: " + extracted);
	}

	/** AI 节点 execute：写 target + aiResult 别名，shape 标题「AI 处理」。 */
	static void testAiNodeExecute() {
		AiExecutor executor = new AiExecutor((expr, vars) -> vars.get("input"), null, null);
		eq(executor.supportShape(), "ai", "supportShape ai");
		eq(executor.shape().getTitle(), "AI 处理", "shape title");
		GitleeNode node = new GitleeNode();
		Map<String, Object> props = new HashMap<>();
		props.put("ai-mode", "classify");
		props.put("ai-source", "${input}");
		props.put("ai-categories", "科技,体育,财经");
		props.put("ai-target", "category");
		node.setJsonProperty(props);
		Map<String, Object> variables = new HashMap<>();
		variables.put("input", "股市大涨，银行股领涨市场，基金净值创新高");
		executor.execute(node, new GitleeContext(), variables);
		eq(variables.get("category"), "财经", "execute classify -> target");
		eq(variables.get("aiResult"), "财经", "execute classify -> aiResult alias");
		System.out.println("aiNodeExecute ok: category=" + variables.get("category"));
	}

	/** 配置判定：mode() 五条件、view() 不回显 Key、加密往返。 */
	static void testConfigModeAndView() {
		AiConfig cfg = new AiConfig();
		eq(AiConfigService.modeOf(cfg), "local", "default local");
		cfg.setEnabled(true);
		cfg.setProvider("openai");
		cfg.setBaseUrl("https://api.example.com/v1");
		cfg.setModel("gpt-x");
		eq(AiConfigService.modeOf(cfg), "local", "no key -> local");
		CredentialCrypto crypto = new CredentialCrypto("test-credential-key");
		cfg.setApiKeyCipher(crypto.encrypt("sk-secret-123"));
		eq(AiConfigService.modeOf(cfg), "llm", "all set -> llm");
		cfg.setProvider("local");
		eq(AiConfigService.modeOf(cfg), "local", "provider local -> local");
		cfg.setProvider("deepseek");

		AiConfigService service = new AiConfigService(null, crypto);
		Map<String, Object> view = service.view(cfg);
		eq(view.get("hasApiKey"), true, "view hasApiKey");
		eq(view.get("mode"), "llm", "view mode llm");
		eq(view.get("cryptoKeyConfigured"), true, "view cryptoKeyConfigured");
		ok(!String.valueOf(view).contains("sk-secret-123"), "view never echoes api key");
		ok(!String.valueOf(view).contains(cfg.getApiKeyCipher()), "view never echoes cipher");
		eq(crypto.decrypt(cfg.getApiKeyCipher()), "sk-secret-123", "cipher roundtrip");
		System.out.println("configMode ok: view=" + view);
	}

	/** LLM 客户端：endpoint 拼接、请求体、响应解析与报错。 */
	static void testLlmClientParsing() {
		eq(LlmClient.endpoint("https://api.example.com/v1"),
				"https://api.example.com/v1/chat/completions", "endpoint append");
		eq(LlmClient.endpoint("https://api.example.com/v1/"),
				"https://api.example.com/v1/chat/completions", "endpoint trailing slash");
		eq(LlmClient.endpoint("https://api.example.com/v1/chat/completions"),
				"https://api.example.com/v1/chat/completions", "endpoint no double");
		String body = LlmClient.buildRequestBody("gpt-x", "sys", "hello");
		ok(body.contains("\"model\":\"gpt-x\"") && body.contains("\"temperature\":0.2")
				&& body.contains("hello"), "request body: " + body);
		eq(LlmClient.parseContent(
				"{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\" 你好 \"}}]}"),
				"你好", "parse content");
		boolean thrown = false;
		try {
			LlmClient.parseContent("{\"error\":{\"message\":\"invalid api key\"}}");
		} catch (IllegalStateException e) {
			thrown = e.getMessage().contains("invalid api key");
		}
		ok(thrown, "parse error surfaces reason");
		System.out.println("llmClient ok");
	}
}
