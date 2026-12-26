package org.gitlee.flow.core.service;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.apache.commons.lang3.StringUtils;
import org.gitlee.flow.core.model.ExportTask;
import org.gitlee.flow.core.repository.ExportTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 异步导出任务：提交后后台生成 CSV/JSON/JSONL 内容，完成后给签名下载链接（过期失效）。
 * 签名 = HMAC-SHA256(secret, taskId + "." + expiresEpochMs)，secret 走配置 gitlee.export.sign-secret。
 */
@Service
public class ExportTaskService {

	private static final Logger log = LoggerFactory.getLogger(ExportTaskService.class);

	private final ExportTaskRepository repository;
	private final ExecutionOutputService outputService;

	@Value("${gitlee.export.sign-secret:gitlee-flow-change-me}")
	private String signSecret;

	@Value("${gitlee.export.link-expire-minutes:60}")
	private int linkExpireMinutes;

	public ExportTaskService(ExportTaskRepository repository, ExecutionOutputService outputService) {
		this.repository = repository;
		this.outputService = outputService;
	}

	@Transactional
	public Map<String, Object> submit(String executionId, String flowId, String format) {
		ExportTask task = new ExportTask();
		task.setId(UUID.randomUUID().toString().replace("-", ""));
		task.setExecutionId(StringUtils.trimToNull(executionId));
		task.setFlowId(StringUtils.trimToNull(flowId));
		String fmt = StringUtils.defaultIfBlank(format, "csv").trim().toLowerCase();
		if (!fmt.equals("csv") && !fmt.equals("json") && !fmt.equals("jsonl")) {
			fmt = "csv";
		}
		task.setFormat(fmt);
		task.setStatus(ExportTask.PENDING);
		Date now = new Date();
		task.setCreateDate(now);
		task.setUpdateDate(now);
		task.setExpiresAt(new Date(now.getTime() + Math.max(1, linkExpireMinutes) * 60000L));
		repository.save(task);
		String taskId = task.getId();
		CompletableFuture.runAsync(() -> runTask(taskId));
		return view(task);
	}

	@Transactional
	public void runTask(String taskId) {
		ExportTask task = repository.findById(taskId).orElse(null);
		if (task == null) {
			return;
		}
		try {
			task.setStatus(ExportTask.RUNNING);
			task.setUpdateDate(new Date());
			repository.save(task);
			String content = switch (task.getFormat()) {
				case "json" -> com.alibaba.fastjson2.JSON.toJSONString(
						outputService.query(task.getExecutionId(), task.getFlowId(), 1, 500).get("rows"));
				case "jsonl" -> outputService.exportJsonl(task.getExecutionId(), task.getFlowId());
				default -> "\uFEFF" + outputService.exportCsv(task.getExecutionId(), task.getFlowId());
			};
			task.setContent(content);
			task.setRowCount(outputService.count(task.getExecutionId(), task.getFlowId()));
			task.setStatus(ExportTask.DONE);
		} catch (Exception e) {
			log.warn("异步导出任务 {} 失败: {}", taskId, e.getMessage());
			task.setStatus(ExportTask.FAILED);
			task.setErrorMessage(StringUtils.abbreviate(String.valueOf(e.getMessage()), 512));
		}
		task.setUpdateDate(new Date());
		repository.save(task);
	}

	public ExportTask get(String id) {
		return repository.findById(id).orElse(null);
	}

	public Map<String, Object> view(ExportTask task) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("id", task.getId());
		view.put("executionId", task.getExecutionId());
		view.put("flowId", task.getFlowId());
		view.put("format", task.getFormat());
		view.put("status", task.getStatus());
		view.put("rowCount", task.getRowCount());
		view.put("errorMessage", task.getErrorMessage());
		view.put("expiresAt", task.getExpiresAt());
		view.put("createDate", task.getCreateDate());
		if (ExportTask.DONE.equals(task.getStatus())) {
			long expires = task.getExpiresAt() == null ? 0 : task.getExpiresAt().getTime();
			view.put("downloadUrl", "/gitlee/export-tasks/" + task.getId() + "/download?expires=" + expires
					+ "&sign=" + sign(task.getId(), expires));
		}
		return view;
	}

	/** 校验签名链接：未过期且签名匹配 */
	public boolean verify(String taskId, long expires, String sign) {
		if (expires < System.currentTimeMillis() || sign == null) {
			return false;
		}
		return sign(taskId, expires).equals(sign);
	}

	String sign(String taskId, long expires) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(signSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			byte[] digest = mac.doFinal((taskId + "." + expires).getBytes(StandardCharsets.UTF_8));
			StringBuilder sb = new StringBuilder();
			for (byte b : digest) {
				sb.append(String.format("%02x", b));
			}
			return sb.toString();
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
