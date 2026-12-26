package org.gitlee.flow.controller;

import java.util.NoSuchElementException;

import jakarta.persistence.EntityNotFoundException;

import org.gitlee.flow.model.JsonBean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 全局异常处理：统一返回 {code:0, message:"...", data:null} JSON。
 * 参数/校验错误 400，资源不存在 404，其余 500（不向前端泄漏堆栈）。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<JsonBean<Object>> handleIllegalArgument(IllegalArgumentException e) {
		return error(HttpStatus.BAD_REQUEST, e.getMessage());
	}

	@ExceptionHandler({ MethodArgumentNotValidException.class, BindException.class,
			MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
			HttpMessageNotReadableException.class })
	public ResponseEntity<JsonBean<Object>> handleBadRequest(Exception e) {
		String message = e.getMessage();
		if (e instanceof MethodArgumentNotValidException valid
				&& valid.getBindingResult().getFieldError() != null) {
			message = valid.getBindingResult().getFieldError().getDefaultMessage();
		} else if (e instanceof HttpMessageNotReadableException) {
			message = "请求内容不是合法 JSON";
		}
		return error(HttpStatus.BAD_REQUEST, message);
	}

	@ExceptionHandler({ EntityNotFoundException.class, NoSuchElementException.class })
	public ResponseEntity<JsonBean<Object>> handleNotFound(Exception e) {
		return error(HttpStatus.NOT_FOUND, "资源不存在");
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<JsonBean<Object>> handleException(Exception e) {
		log.error("接口处理异常", e);
		String message = e.getMessage() == null ? "服务器内部错误" : e.getMessage();
		return error(HttpStatus.INTERNAL_SERVER_ERROR, message);
	}

	private ResponseEntity<JsonBean<Object>> error(HttpStatus status, String message) {
		return ResponseEntity.status(status)
				.body(new JsonBean<>(0, message == null || message.isBlank() ? status.getReasonPhrase() : message));
	}
}
