package org.gitlee.flow.core.io;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import org.jsoup.Connection.Response;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.gitlee.flow.io.GitleeResponse;

import com.alibaba.fastjson2.JSON;

/**
 * 响应对象：状态码/头/cookie/原始字节自持，不再绑定 jsoup Connection，
 * 使传输层可换成可取消（disconnect）的实现。getHtml 按 charset 解码，
 * setCharset 后重新解码（与原 jsoup Response 行为一致）。
 */
public class HttpResponse implements GitleeResponse {

	private final int statusCode;
	private final Map<String, String> headers;
	private final Map<String, String> cookies;
	private final byte[] bytes;
	private final String contentType;
	private final String finalUrl;
	private volatile String charset;

	public HttpResponse() {
		this(0, Map.of(), Map.of(), new byte[0], null, null, null);
	}

	public HttpResponse(Response response) {
		this(response.statusCode(), response.headers(), response.cookies(),
				response.bodyAsBytes(), response.contentType(), response.url().toString(),
				response.charset());
	}

	public HttpResponse(int statusCode, Map<String, String> headers, Map<String, String> cookies,
			byte[] bytes, String contentType, String finalUrl, String charset) {
		this.statusCode = statusCode;
		this.headers = headers == null ? Map.of() : new LinkedHashMap<>(headers);
		this.cookies = cookies == null ? Map.of() : new LinkedHashMap<>(cookies);
		this.bytes = bytes == null ? new byte[0] : bytes;
		this.contentType = contentType;
		this.finalUrl = finalUrl;
		this.charset = charset;
	}

	@Override
	public int getStatusCode() {
		return statusCode;
	}

	@Override
	public String getHtml() {
		Charset cs = StandardCharsets.UTF_8;
		if (charset != null && !charset.isBlank()) {
			try {
				cs = Charset.forName(charset.trim());
			} catch (Exception ignored) {
			}
		}
		return new String(bytes, cs);
	}

	@Override
	public Object getJson() {
		return JSON.parse(getHtml());
	}

	public Document getDocument() {
		return Jsoup.parse(getHtml(), finalUrl == null ? "" : finalUrl);
	}

	@Override
	public Map<String, String> getCookies() {
		return cookies;
	}

	@Override
	public Map<String, String> getHeaders() {
		return headers;
	}

	@Override
	public byte[] getBytes() {
		return bytes;
	}

	@Override
	public String getContentType() {
		return contentType;
	}

	public String getFinalUrl() {
		return finalUrl;
	}

	@Override
	public void setCharset(String charset) {
		this.charset = charset;
	}
}
