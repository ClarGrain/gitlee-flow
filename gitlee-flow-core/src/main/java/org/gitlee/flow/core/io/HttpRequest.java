package org.gitlee.flow.core.io;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.jsoup.Connection;
import org.jsoup.Connection.Method;
import org.jsoup.Connection.Response;
import org.jsoup.Jsoup;

/**
 * 请求对象包装类
 * @author Administrator
 *
 */
public class HttpRequest {
	
	private Connection connection = null;
	
	public static HttpRequest create(){
		return new HttpRequest();
	}
	
	public HttpRequest url(String url){
		this.connection = Jsoup.connect(url);
		this.connection.method(Method.GET);
		this.connection.timeout(60000);
		return this;
	}
	
	public HttpRequest headers(Map<String,String> headers){
		this.connection.headers(headers);
		return this;
	}
	
	public HttpRequest header(String key,String value){
		this.connection.header(key, value);
		return this;
	}
	
	public HttpRequest header(String key,Object value){
		if(value != null){
			this.connection.header(key,value.toString());
		}
		return this;
	}
	
	public HttpRequest contentType(String contentType){
		this.connection.header("Content-Type", contentType);
		return this;
	}
	
	public HttpRequest data(String key,String value){
		this.connection.data(key, value);
		return this;
	}
	
	public HttpRequest data(String key,Object value){
		if(value != null){
			this.connection.data(key, value.toString());
		}
		return this;
	}
	
	public HttpRequest data(String key,String filename,InputStream is){
		this.connection.data(key, filename, is);
		return this;
	}
	
	public HttpRequest data(Object body){
		if(body != null){
			this.connection.requestBody(body.toString());	
		}
		return this;
	}
	
	public HttpRequest data(Map<String,String> data){
		this.connection.data(data);
		return this;
	}
	
	public HttpRequest method(String method){
		this.connection.method(Method.valueOf(method));
		return this;
	}
	
	public HttpRequest followRedirect(boolean followRedirects){
		this.connection.followRedirects(followRedirects);
		return this;
	}
	
	public HttpRequest timeout(int timeout){
		this.connection.timeout(timeout);
		return this;
	}
	
	public HttpRequest proxy(String host,int port){
		this.connection.proxy(host, port);
		return this;
	}

	/** 使用 java.net.Proxy（支持 HTTP / SOCKS5）；HTTP 代理带账号时加 Proxy-Authorization 头 */
	public HttpRequest proxy(java.net.Proxy proxy,String username,String password){
		this.connection.proxy(proxy);
		if(proxy != null && proxy.type() == java.net.Proxy.Type.HTTP
				&& username != null && !username.isBlank()){
			String auth = username + ":" + (password == null ? "" : password);
			this.connection.header("Proxy-Authorization",
					"Basic " + java.util.Base64.getEncoder().encodeToString(auth.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		}
		return this;
	}
	
	public HttpRequest validateTLSCertificates(boolean value){
		if(!value){
			// jsoup 1.18 removed validateTLSCertificates; use trust-all SSLSocketFactory
			try{
				TrustManager[] trustAll = new TrustManager[]{new X509TrustManager(){
					public X509Certificate[] getAcceptedIssuers(){ return new X509Certificate[0]; }
					public void checkClientTrusted(X509Certificate[] certs, String authType){}
					public void checkServerTrusted(X509Certificate[] certs, String authType){}
				}};
				SSLContext sslContext = SSLContext.getInstance("TLS");
				sslContext.init(null, trustAll, new SecureRandom());
				this.connection.sslSocketFactory(sslContext.getSocketFactory());
			}catch(Exception e){
				throw new IllegalStateException("SSLContext init failed", e);
			}
		}
		return this;
	}
	
	public HttpResponse execute() throws IOException{
		this.connection.ignoreContentType(true);
		this.connection.ignoreHttpErrors(true);
		this.connection.maxBodySize(0);
		
		Response response = connection.execute();
		return new HttpResponse(response);
	}
}
