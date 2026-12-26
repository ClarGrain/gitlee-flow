package org.gitlee.flow.core.io;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.gitlee.flow.context.GitleeContext;

/**
 * 请求对象（可取消传输层）。
 *
 * 原实现走 jsoup Connection.execute()：socket 读阻塞时 interrupt 无效、
 * 也没有 abort 句柄，取消/超时只能等读超时。现改 HttpURLConnection：
 * execute(context) 把 conn.disconnect() 注册为 context 取消钩子，
 * 取消/超时时从另一线程断开连接，阻塞读立即抛错真停；分块读之间
 * 也检查 context/中断。语义兼容原 jsoup 行为：GET 参数拼 query、
 * POST 参数 form-urlencoded、文件参数 multipart、跟随重定向（带 cookie）、
 * gzip/deflate 自动解压、charset 按响应头/meta 探测、HTTP/SOCKS 代理。
 */
public class HttpRequest {

	private static final int DEFAULT_TIMEOUT_MS = 60000;
	private static final int MAX_TIMEOUT_MS = 600000;
	private static final int MAX_REDIRECTS = 10;
	private static final String DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
			+ "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";
	private static final Pattern CHARSET_PATTERN = Pattern.compile(
			"(?i)charset\\s*=\\s*[\"']?([a-zA-Z0-9._-]+)");

	private String url;
	private String method = "GET";
	private int timeoutMs = DEFAULT_TIMEOUT_MS;
	private boolean followRedirects = true;
	private Proxy proxy;
	private SSLSocketFactory trustAllFactory;
	/** 小写头名 -> [原名, 值]，后设覆盖先设 */
	private final Map<String, String[]> headers = new LinkedHashMap<>();
	private final List<Object[]> data = new ArrayList<>(); // [key, value, filename, stream]
	private String rawBody;

	public static HttpRequest create() {
		return new HttpRequest();
	}

	public HttpRequest url(String url) {
		this.url = url;
		this.method = "GET";
		this.timeoutMs = DEFAULT_TIMEOUT_MS;
		return this;
	}

	public HttpRequest headers(Map<String, String> headers) {
		if (headers != null) {
			headers.forEach(this::header);
		}
		return this;
	}

	public HttpRequest header(String key, String value) {
		if (key != null && value != null) {
			headers.put(key.toLowerCase(Locale.ROOT), new String[] { key, value });
		}
		return this;
	}

	public HttpRequest header(String key, Object value) {
		if (value != null) {
			header(key, value.toString());
		}
		return this;
	}

	public HttpRequest contentType(String contentType) {
		if (contentType != null) {
			header("Content-Type", contentType);
		}
		return this;
	}

	public HttpRequest data(String key, String value) {
		data.add(new Object[] { key, value == null ? "" : value, null, null });
		return this;
	}

	public HttpRequest data(String key, Object value) {
		if (value != null) {
			data(key, value.toString());
		}
		return this;
	}

	public HttpRequest data(String key, String filename, InputStream is) {
		data.add(new Object[] { key, null, filename, is });
		return this;
	}

	public HttpRequest data(Object body) {
		if (body != null) {
			this.rawBody = body.toString();
		}
		return this;
	}

	public HttpRequest data(Map<String, String> data) {
		if (data != null) {
			data.forEach(this::data);
		}
		return this;
	}

	public HttpRequest method(String method) {
		if (method != null && !method.isBlank()) {
			this.method = method.trim().toUpperCase(Locale.ROOT);
		}
		return this;
	}

	public HttpRequest followRedirect(boolean followRedirects) {
		this.followRedirects = followRedirects;
		return this;
	}

	/** 超时钳制：&lt;=0 用默认 60s（原 jsoup 0=无限等待，取消也停不掉），上限 600s */
	public HttpRequest timeout(int timeout) {
		this.timeoutMs = timeout <= 0 ? DEFAULT_TIMEOUT_MS : Math.min(timeout, MAX_TIMEOUT_MS);
		return this;
	}

	public HttpRequest proxy(String host, int port) {
		this.proxy = new Proxy(Proxy.Type.HTTP, new java.net.InetSocketAddress(host, port));
		return this;
	}

	/** 使用 java.net.Proxy（支持 HTTP / SOCKS5）；HTTP 代理带账号时加 Proxy-Authorization 头 */
	public HttpRequest proxy(Proxy proxy, String username, String password) {
		this.proxy = proxy;
		if (proxy != null && proxy.type() == Proxy.Type.HTTP
				&& username != null && !username.isBlank()) {
			String auth = username + ":" + (password == null ? "" : password);
			header("Proxy-Authorization", "Basic " + java.util.Base64.getEncoder()
					.encodeToString(auth.getBytes(StandardCharsets.UTF_8)));
		}
		return this;
	}

	public HttpRequest validateTLSCertificates(boolean value) {
		if (!value) {
			try {
				TrustManager[] trustAll = new TrustManager[] { new X509TrustManager() {
					public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
					public void checkClientTrusted(X509Certificate[] certs, String authType) { }
					public void checkServerTrusted(X509Certificate[] certs, String authType) { }
				} };
				SSLContext sslContext = SSLContext.getInstance("TLS");
				sslContext.init(null, trustAll, new SecureRandom());
				this.trustAllFactory = sslContext.getSocketFactory();
			} catch (Exception e) {
				throw new IllegalStateException("SSLContext init failed", e);
			}
		}
		return this;
	}

	public HttpResponse execute() throws IOException {
		return execute(null);
	}

	/**
	 * 执行请求。context 非空时注册断开钩子：context.requestStop()（取消/超时/
	 * 失败率停批）会 disconnect 当前连接，阻塞中的 connect/读立即中断。
	 */
	public HttpResponse execute(GitleeContext context) throws IOException {
		if (url == null || url.isBlank()) {
			throw new IOException("请求 url 为空");
		}
		if (context != null) {
			context.checkRunning();
		}
		AtomicReference<HttpURLConnection> current = new AtomicReference<>();
		AutoCloseable hook = context == null ? null : context.registerCancellationHook(() -> {
			HttpURLConnection conn = current.get();
			if (conn != null) {
				conn.disconnect();
			}
		});
		try {
			return executeFollowingRedirects(context, current);
		} catch (CancellationException e) {
			throw e;
		} catch (IOException e) {
			if (context != null && !context.isRunning()) {
				throw new CancellationException("HTTP 请求已取消/超时停止: " + url);
			}
			throw e;
		} finally {
			if (hook != null) {
				try {
					hook.close();
				} catch (Exception ignored) {
				}
			}
		}
	}

	private HttpResponse executeFollowingRedirects(GitleeContext context,
			AtomicReference<HttpURLConnection> current) throws IOException {
		String currentUrl = url;
		String currentMethod = method;
		boolean sendData = true;
		Map<String, String> cookieJar = new LinkedHashMap<>();
		for (int redirect = 0; ; redirect++) {
			if (context != null) {
				context.checkRunning();
			}
			boolean queryData = sendData && isQueryMethod(currentMethod);
			String requestUrl = queryData && !data.isEmpty() ? appendQuery(currentUrl, data) : currentUrl;
			HttpURLConnection conn = open(requestUrl, currentMethod, cookieJar);
			current.set(conn);
			try {
				if (sendData && !queryData && hasBody(currentMethod)) {
					writeBody(conn);
				}
				int status = conn.getResponseCode();
				Map<String, String> responseHeaders = new LinkedHashMap<>();
				Map<String, String> responseCookies = new LinkedHashMap<>();
				conn.getHeaderFields().forEach((name, values) -> {
					if (name == null || values == null || values.isEmpty()) {
						return;
					}
					if ("set-cookie".equalsIgnoreCase(name)) {
						values.forEach(v -> parseCookie(v, responseCookies));
					}
					responseHeaders.put(name, String.join(", ", values));
				});
				cookieJar.putAll(responseCookies);
				String location = conn.getHeaderField("Location");
				if (followRedirects && isRedirect(status) && location != null && !location.isBlank()) {
					if (redirect >= MAX_REDIRECTS) {
						throw new IOException("重定向次数超过 " + MAX_REDIRECTS + ": " + url);
					}
					drainQuietly(conn);
					currentUrl = new URL(new URL(requestUrl), location).toString();
					if (status == 303 || ((status == 301 || status == 302) && "POST".equals(currentMethod))) {
						currentMethod = "GET";
						sendData = false;
					}
					continue;
				}
				byte[] bytes = readBody(conn, status, context);
				String contentType = conn.getContentType();
				String charset = charsetOf(contentType, bytes);
				return new HttpResponse(status, responseHeaders, responseCookies, bytes,
						contentType, requestUrl, charset);
			} finally {
				current.compareAndSet(conn, null);
				conn.disconnect();
			}
		}
	}

	private HttpURLConnection open(String requestUrl, String requestMethod,
			Map<String, String> cookieJar) throws IOException {
		URL target = new URL(requestUrl);
		HttpURLConnection conn = (HttpURLConnection) (proxy == null
				? target.openConnection() : target.openConnection(proxy));
		conn.setConnectTimeout(timeoutMs);
		conn.setReadTimeout(timeoutMs);
		conn.setInstanceFollowRedirects(false);
		conn.setUseCaches(false);
		try {
			conn.setRequestMethod(requestMethod);
		} catch (java.net.ProtocolException e) {
			throw new IOException("不支持的 HTTP 方法 " + requestMethod + "（HttpURLConnection 限制）", e);
		}
		if (conn instanceof HttpsURLConnection https && trustAllFactory != null) {
			https.setSSLSocketFactory(trustAllFactory);
			https.setHostnameVerifier((host, session) -> true);
		}
		boolean hasUa = false;
		boolean hasAcceptEncoding = false;
		for (String[] header : headers.values()) {
			String lower = header[0].toLowerCase(Locale.ROOT);
			if (lower.equals("host") || lower.equals("content-length") || lower.equals("connection")) {
				continue;
			}
			conn.setRequestProperty(header[0], header[1]);
			hasUa |= lower.equals("user-agent");
			hasAcceptEncoding |= lower.equals("accept-encoding");
		}
		if (!hasUa) {
			conn.setRequestProperty("User-Agent", DEFAULT_UA);
		}
		if (!hasAcceptEncoding) {
			conn.setRequestProperty("Accept-Encoding", "gzip, deflate");
		}
		if (!cookieJar.isEmpty()) {
			// 重定向 Set-Cookie 合并进原 Cookie 头（同名覆盖），登录跳转不断会话
			Map<String, String> merged = new LinkedHashMap<>();
			String[] original = headers.get("cookie");
			if (original != null) {
				for (String part : original[1].split(";")) {
					parseCookie(part.trim(), merged);
				}
			}
			merged.putAll(cookieJar);
			StringBuilder cookie = new StringBuilder();
			merged.forEach((k, v) -> {
				if (cookie.length() > 0) cookie.append("; ");
				cookie.append(k).append('=').append(v);
			});
			conn.setRequestProperty("Cookie", cookie.toString());
		}
		return conn;
	}

	private void writeBody(HttpURLConnection conn) throws IOException {
		byte[] body;
		boolean hasFile = data.stream().anyMatch(d -> d[3] != null);
		if (rawBody != null) {
			body = rawBody.getBytes(StandardCharsets.UTF_8);
		} else if (hasFile) {
			String boundary = "----GitleeFlow" + Long.toHexString(System.nanoTime());
			conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
			body = multipartBody(boundary);
		} else if (!data.isEmpty()) {
			if (!headers.containsKey("content-type")) {
				conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
			}
			body = encodeForm(data).getBytes(StandardCharsets.UTF_8);
		} else {
			body = new byte[0];
		}
		conn.setDoOutput(true);
		conn.setFixedLengthStreamingMode(body.length);
		try (OutputStream out = conn.getOutputStream()) {
			out.write(body);
		}
	}

	private byte[] multipartBody(String boundary) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (Object[] item : data) {
			out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
			if (item[3] != null) {
				String filename = item[2] == null ? "file" : String.valueOf(item[2]).replace("\"", "'");
				out.write(("Content-Disposition: form-data; name=\"" + item[0]
						+ "\"; filename=\"" + filename + "\"\r\n").getBytes(StandardCharsets.UTF_8));
				out.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.UTF_8));
				((InputStream) item[3]).transferTo(out);
			} else {
				out.write(("Content-Disposition: form-data; name=\"" + item[0] + "\"\r\n\r\n")
						.getBytes(StandardCharsets.UTF_8));
				out.write(String.valueOf(item[1]).getBytes(StandardCharsets.UTF_8));
			}
			out.write("\r\n".getBytes(StandardCharsets.UTF_8));
		}
		out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
		return out.toByteArray();
	}

	private byte[] readBody(HttpURLConnection conn, int status, GitleeContext context) throws IOException {
		InputStream in = status >= 400 ? conn.getErrorStream() : null;
		if (in == null) {
			try {
				in = conn.getInputStream();
			} catch (IOException e) {
				in = conn.getErrorStream();
				if (in == null) {
					throw e;
				}
			}
		}
		String encoding = conn.getContentEncoding();
		if (encoding != null && encoding.toLowerCase(Locale.ROOT).contains("gzip")) {
			in = new GZIPInputStream(in);
		} else if (encoding != null && encoding.toLowerCase(Locale.ROOT).contains("deflate")) {
			in = new InflaterInputStream(in);
		}
		try (InputStream stream = in) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buffer = new byte[8192];
			int read;
			while ((read = stream.read(buffer)) != -1) {
				if (context != null && !context.isRunning()) {
					conn.disconnect();
					throw new CancellationException("HTTP 请求已取消/超时停止: " + url);
				}
				if (Thread.currentThread().isInterrupted()) {
					conn.disconnect();
					throw new CancellationException("HTTP 请求被中断: " + url);
				}
				out.write(buffer, 0, read);
			}
			return out.toByteArray();
		}
	}

	private static void drainQuietly(HttpURLConnection conn) {
		try {
			InputStream in = conn.getInputStream();
			if (in != null) {
				in.readAllBytes();
				in.close();
			}
		} catch (Exception ignored) {
		}
	}

	private static boolean isQueryMethod(String method) {
		return "GET".equals(method) || "HEAD".equals(method) || "DELETE".equals(method);
	}

	private static boolean hasBody(String method) {
		return "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method);
	}

	private static boolean isRedirect(int status) {
		return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
	}

	/* ---- 纯函数（单测覆盖） ---- */

	static String encodeForm(List<Object[]> data) {
		StringBuilder sb = new StringBuilder();
		for (Object[] item : data) {
			if (item[3] != null) {
				continue;
			}
			if (sb.length() > 0) {
				sb.append('&');
			}
			sb.append(URLEncoder.encode(String.valueOf(item[0]), StandardCharsets.UTF_8))
					.append('=')
					.append(URLEncoder.encode(String.valueOf(item[1]), StandardCharsets.UTF_8));
		}
		return sb.toString();
	}

	static String appendQuery(String url, List<Object[]> data) {
		String query = encodeForm(data);
		if (query.isEmpty()) {
			return url;
		}
		String separator = url.contains("?") ? (url.endsWith("?") || url.endsWith("&") ? "" : "&") : "?";
		return url + separator + query;
	}

	static void parseCookie(String setCookie, Map<String, String> cookies) {
		if (setCookie == null) {
			return;
		}
		String first = setCookie.split(";", 2)[0].trim();
		int eq = first.indexOf('=');
		if (eq > 0) {
			cookies.put(first.substring(0, eq).trim(), first.substring(eq + 1).trim());
		}
	}

	static String charsetOf(String contentType, byte[] bytes) {
		if (contentType != null) {
			Matcher matcher = CHARSET_PATTERN.matcher(contentType);
			if (matcher.find()) {
				return matcher.group(1);
			}
		}
		if (bytes != null && bytes.length > 0) {
			String head = new String(bytes, 0, Math.min(bytes.length, 2048), StandardCharsets.ISO_8859_1);
			Matcher matcher = CHARSET_PATTERN.matcher(head);
			if (matcher.find()) {
				return matcher.group(1);
			}
		}
		return "UTF-8";
	}
}
