/* 单节点调试：底部抽屉三栏（输入 / 输出表格·JSON切换 / 日志指标），失败卡置顶+部分结果，快照分屏。
   隔离执行：不落正式数据/不发告警/去重只模拟（后端保证）。支持未保存草稿（直接传当前 XML）。 */
(function () {
	var debugSeq = 0;
	var currentDebugId = null;
	var lastResult = null;
	var outputView = 'table'; // table | json
	var showSnapshot = false;
	var snapshotView = 'preview'; // preview=沙箱iframe渲染 | source=纯文本源码

	function esc(v) {
		return String(v == null ? '' : v).replace(/[&<>"']/g, function (c) {
			return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
		});
	}
	/* 失败快照 HTML 清理（纵深防御，后端 snapshotHtmlSanitized 已清理一层）：
	   DOMParser 重构后删除脚本/框架/表单/样式等危险标签、全部 on* 事件属性、
	   href/src/srcset/action 等资源与导航属性（javascript:/data:text/html 等一并消失）。
	   清理结果只进 sandbox="" 的 iframe（无 allow-scripts/allow-same-origin），
	   原始快照只以 textContent 纯文本展示，永不 innerHTML。 */
	function sanitizeSnapshotHtml(html) {
		if (!html) return '';
		var doc = new DOMParser().parseFromString(String(html), 'text/html');
		var dangerous = 'script,iframe,object,embed,form,base,meta,link,frame,frameset,'
			+ 'applet,svg,math,template,style,title,noscript,audio,video,source,track,'
			+ 'button,input,select,textarea,keygen,menuitem';
		doc.querySelectorAll(dangerous).forEach(function (el) { el.remove(); });
		doc.querySelectorAll('*').forEach(function (el) {
			Array.prototype.slice.call(el.attributes || []).forEach(function (attr) {
				var name = attr.name.toLowerCase();
				var value = String(attr.value || '').trim().toLowerCase();
				if (name.indexOf('on') === 0 || name === 'href' || name === 'src'
					|| name === 'srcset' || name === 'action' || name === 'formaction'
					|| name === 'style' || name === 'background' || name === 'poster'
					|| name === 'data' || name === 'xlink:href' || name === 'srcdoc'
					|| value.indexOf('javascript:') === 0 || value.indexOf('vbscript:') === 0
					|| value.indexOf('data:text/html') === 0) {
					el.removeAttribute(attr.name);
				}
			});
		});
		return doc.body ? doc.body.innerHTML : '';
	}
	window.gfSanitizeSnapshotHtml = sanitizeSnapshotHtml;
	function pretty(v) {
		try { return JSON.stringify(v == null ? {} : v, null, 2); } catch (e) { return String(v); }
	}
	function ensureDrawer() {
		if (document.getElementById('gf-debug-drawer')) return;
		var drawer = document.createElement('div');
		drawer.id = 'gf-debug-drawer';
		drawer.innerHTML =
			'<div class="gf-debug-head">'
			+ '<b>调试此节点</b><span class="gf-debug-node" id="gf-debug-node">未选中</span>'
			+ '<span class="gf-debug-status" id="gf-debug-status">就绪</span>'
			+ '<label>输入模式 <select id="gf-debug-mode">'
			+ '<option value="manual">手动变量</option><option value="upstream_sample">上游链采样</option>'
			+ '<option value="empty">空输入</option></select></label>'
			+ '<label>样本上限 <input id="gf-debug-limit" type="number" value="10" min="1" max="100"></label>'
			+ '<button type="button" class="layui-btn layui-btn-sm" id="gf-debug-run">运行调试</button>'
			+ '<button type="button" class="layui-btn layui-btn-sm layui-btn-primary" id="gf-debug-cancel" disabled>取消</button>'
			+ '<button type="button" class="layui-btn layui-btn-sm layui-btn-primary" id="gf-debug-snapshot-btn">失败快照</button>'
			+ '<span class="gf-debug-isolated">隔离执行 · 不写正式数据</span>'
			+ '<button type="button" class="gf-debug-close" id="gf-debug-close" title="关闭">✕</button>'
			+ '</div>'
			+ '<div class="gf-debug-failure" id="gf-debug-failure" style="display:none"></div>'
			+ '<div class="gf-debug-cols">'
			+ '<section class="gf-debug-col"><h4>输入变量</h4>'
			+ '<textarea id="gf-debug-input" spellcheck="false" placeholder=\'{"resp":{"html":"<html>…","statusCode":200}}\'></textarea>'
			+ '<div class="gf-debug-hint">手动模式填 JSON；resp 可传 {html,statusCode} 喂页面。Cookie/Token 展示自动脱敏。</div>'
			+ '<pre class="gf-debug-pre" id="gf-debug-input-view"></pre></section>'
			+ '<section class="gf-debug-col gf-debug-col-output"><h4>输出预览'
			+ '<span class="gf-debug-toggle"><button type="button" data-view="table" class="gf-on">表格</button>'
			+ '<button type="button" data-view="json">JSON</button></span></h4>'
			+ '<div id="gf-debug-output"></div>'
			+ '<div id="gf-debug-schema"></div></section>'
			+ '<section class="gf-debug-col" id="gf-debug-snapshot-col" style="display:none"><h4>失败页面快照'
			+ '<span class="gf-debug-toggle"><button type="button" data-snapshot-view="preview" class="gf-on">沙箱预览</button>'
			+ '<button type="button" data-snapshot-view="source">源码</button></span></h4>'
			+ '<iframe id="gf-debug-snapshot-frame" class="gf-debug-snapshot-frame" sandbox=""'
			+ ' referrerpolicy="no-referrer" title="失败页面快照（沙箱预览）"></iframe>'
			+ '<pre class="gf-debug-pre gf-debug-snapshot" id="gf-debug-snapshot" style="display:none"></pre></section>'
			+ '<section class="gf-debug-col"><h4>日志 / 指标</h4>'
			+ '<div class="gf-debug-metrics" id="gf-debug-metrics"></div>'
			+ '<pre class="gf-debug-pre" id="gf-debug-logs"></pre></section>'
			+ '</div>';
		document.body.appendChild(drawer);
		document.getElementById('gf-debug-close').onclick = function () { drawer.classList.remove('gf-open'); };
		document.getElementById('gf-debug-run').onclick = runDebug;
		document.getElementById('gf-debug-cancel').onclick = cancelDebug;
		document.getElementById('gf-debug-snapshot-btn').onclick = function () {
			showSnapshot = !showSnapshot;
			renderResult();
		};
		drawer.querySelectorAll('[data-snapshot-view]').forEach(function (btn) {
			btn.onclick = function () {
				snapshotView = btn.getAttribute('data-snapshot-view');
				drawer.querySelectorAll('[data-snapshot-view]').forEach(function (b) {
					b.classList.toggle('gf-on', b === btn);
				});
				renderResult();
			};
		});
		drawer.querySelectorAll('.gf-debug-toggle button[data-view]').forEach(function (btn) {
			btn.onclick = function () {
				outputView = btn.getAttribute('data-view');
				drawer.querySelectorAll('.gf-debug-toggle button[data-view]').forEach(function (b) {
					b.classList.toggle('gf-on', b === btn);
				});
				renderResult();
			};
		});
	}

	function selectedCell() {
		try { return editor.getSelectedCell(); } catch (e) { return null; }
	}

	function openDrawer() {
		ensureDrawer();
		var cell = selectedCell();
		var shape = cell && cell.data && cell.data.get ? cell.data.get('shape') : null;
		if (!cell || !shape || shape === 'start') {
			layui.layer.msg('先在画布上选中一个节点再调试');
			return;
		}
		document.getElementById('gf-debug-node').textContent =
			(cell.value || shape) + '（' + shape + ' #' + cell.id + '）';
		document.getElementById('gf-debug-drawer').classList.add('gf-open');
	}

	function setStatus(text, cls) {
		var el = document.getElementById('gf-debug-status');
		el.textContent = text;
		el.className = 'gf-debug-status' + (cls ? ' ' + cls : '');
	}

	function runDebug() {
		var cell = selectedCell();
		if (!cell) { layui.layer.msg('未选中节点'); return; }
		var mode = document.getElementById('gf-debug-mode').value;
		var variables = {};
		if (mode === 'manual') {
			var text = document.getElementById('gf-debug-input').value.trim();
			if (text) {
				try { variables = JSON.parse(text); }
				catch (e) { layui.layer.msg('输入变量不是合法 JSON：' + e.message); return; }
			}
		}
		var limit = parseInt(document.getElementById('gf-debug-limit').value, 10) || 10;
		currentDebugId = 'debug-' + Date.now() + '-' + (++debugSeq);
		setStatus('运行中…', 'gf-running');
		document.getElementById('gf-debug-run').disabled = true;
		document.getElementById('gf-debug-cancel').disabled = false;
		document.getElementById('gf-debug-failure').style.display = 'none';
		fetch('/gitlee/debug/node', {
			method: 'POST',
			headers: { 'Content-Type': 'application/json' },
			body: JSON.stringify({
				xml: editor.getXML(), nodeId: String(cell.id), variables: variables,
				inputMode: mode, sampleLimit: limit, debugId: currentDebugId
			})
		}).then(function (r) { return r.json(); }).then(function (bean) {
			lastResult = (bean && bean.data) || {};
			if (lastResult.snapshotHtml) showSnapshot = true;
			renderResult();
		}).catch(function (e) {
			lastResult = { success: false, status: 'FAILED', error: e.message, errorCode: 'network' };
			renderResult();
		}).finally(function () {
			document.getElementById('gf-debug-run').disabled = false;
			document.getElementById('gf-debug-cancel').disabled = true;
			currentDebugId = null;
		});
	}

	function cancelDebug() {
		if (!currentDebugId) return;
		fetch('/gitlee/debug/cancel/' + encodeURIComponent(currentDebugId), { method: 'POST' })
			.then(function () { setStatus('取消中…', 'gf-running'); });
	}

	function renderResult() {
		var r = lastResult;
		if (!r) return;
		var statusMap = { SUCCESS: ['成功', 'gf-ok'], FAILED: ['失败', 'gf-bad'],
			CANCELLED: ['已取消', 'gf-warn'], TIMEOUT: ['已超时真停', 'gf-warn'],
			BUSY: ['并发已满', 'gf-warn'] };
		var st = statusMap[r.status] || [r.status || '—', ''];
		setStatus(st[0] + (r.durationMs != null ? ' · ' + r.durationMs + ' ms' : ''), st[1]);
		// 失败错误卡置顶（部分结果仍在下方三栏展示）
		var failure = document.getElementById('gf-debug-failure');
		if (!r.success && (r.error || r.failureCategoryLabel)) {
			failure.style.display = '';
			failure.innerHTML = '<b>失败归因：' + esc(r.failureCategoryLabel || '其他')
				+ (r.errorCode ? '（' + esc(r.errorCode) + '）' : '') + '</b>'
				+ (r.failedStage ? '<span>阶段：' + esc(r.failedStage) + '</span>' : '')
				+ '<div>' + esc(r.error || '') + '</div>'
				+ (r.suggestion ? '<div class="gf-debug-suggestion">建议：' + esc(r.suggestion) + '</div>' : '');
		} else {
			failure.style.display = 'none';
		}
		document.getElementById('gf-debug-input-view').textContent = pretty(r.inputVariables);
		// 输出：表格 / JSON
		var out = document.getElementById('gf-debug-output');
		var rows = r.previewRows || [];
		if (outputView === 'json') {
			out.innerHTML = '<pre class="gf-debug-pre">' + esc(pretty(rows)) + '</pre>'
				+ '<h4 style="margin-top:10px">输出变量</h4><pre class="gf-debug-pre">'
				+ esc(pretty(r.outputVariables)) + '</pre>';
		} else if (!rows.length) {
			out.innerHTML = '<div class="gf-debug-hint">无输出行（共 ' + (r.outputCount || 0)
				+ ' 行）。输出变量见 JSON 视图。</div>';
		} else {
			var fields = [];
			rows.forEach(function (row) {
				Object.keys(row || {}).forEach(function (k) { if (fields.indexOf(k) < 0) fields.push(k); });
			});
			out.innerHTML = '<div class="gf-debug-table-wrap"><table class="gf-debug-table"><thead><tr>'
				+ fields.map(function (f) { return '<th>' + esc(f) + '</th>'; }).join('') + '</tr></thead><tbody>'
				+ rows.map(function (row) {
					return '<tr>' + fields.map(function (f) {
						var v = row ? row[f] : null;
						var text = v != null && typeof v === 'object' ? JSON.stringify(v) : String(v == null ? '' : v);
						return '<td title="' + esc(text) + '">' + esc(text) + '</td>';
					}).join('') + '</tr>';
				}).join('') + '</tbody></table></div>'
				+ '<div class="gf-debug-hint">预览 ' + rows.length + ' / 共 ' + (r.outputCount || rows.length) + ' 行</div>';
		}
		// schema + 空值率
		var schema = r.schema || [];
		document.getElementById('gf-debug-schema').innerHTML = schema.length
			? '<h4 style="margin-top:10px">Schema</h4><table class="gf-debug-table"><thead><tr>'
				+ '<th>字段</th><th>类型</th><th>空值率</th><th>样本</th></tr></thead><tbody>'
				+ schema.map(function (f) {
					return '<tr><td>' + esc(f.name) + '</td><td>' + esc(f.type) + '</td><td>'
						+ (f.emptyRate == null ? '—' : (f.emptyRate * 100).toFixed(1) + '%') + '</td><td>'
						+ esc(f.sample == null ? '' : (typeof f.sample === 'object' ? JSON.stringify(f.sample) : f.sample))
						+ '</td></tr>';
				}).join('') + '</tbody></table>'
			: '';
		// 快照分屏：预览=清理后 HTML 进 sandbox iframe；源码=textContent 纯文本
		var snapshotCol = document.getElementById('gf-debug-snapshot-col');
		snapshotCol.style.display = showSnapshot ? '' : 'none';
		var snapshotPre = document.getElementById('gf-debug-snapshot');
		var snapshotFrame = document.getElementById('gf-debug-snapshot-frame');
		snapshotPre.textContent = r.snapshotHtml || '（无失败快照：节点未产生 resp 或未失败）';
		var previewHtml = r.snapshotHtmlSanitized != null
			? sanitizeSnapshotHtml(r.snapshotHtmlSanitized)
			: sanitizeSnapshotHtml(r.snapshotHtml || '');
		// srcdoc 属性赋值（非 innerHTML 拼接）；sandbox="" 禁脚本/同源/表单/弹窗/顶层导航
		snapshotFrame.srcdoc = previewHtml || '<p>（无失败快照）</p>';
		snapshotFrame.style.display = snapshotView === 'preview' ? '' : 'none';
		snapshotPre.style.display = snapshotView === 'source' ? '' : 'none';
		// 日志 / 指标
		document.getElementById('gf-debug-metrics').innerHTML =
			'<span>耗时 <b>' + esc(r.durationMs == null ? '—' : r.durationMs + ' ms') + '</b></span>'
			+ '<span>输出 <b>' + esc(r.outputCount == null ? '—' : r.outputCount) + ' 行</b></span>'
			+ '<span>状态码 <b>' + esc(r.statusCode == null ? '—' : r.statusCode) + '</b></span>'
			+ '<span>模式 <b>' + esc(r.inputMode || 'manual') + '</b></span>'
			+ (r.sideEffectWarning ? '<div class="gf-debug-hint">' + esc(r.sideEffectWarning) + '</div>' : '');
		document.getElementById('gf-debug-logs').textContent = (r.logs || []).map(function (log) {
			return '[' + (log.level || 'info') + '] ' + (log.message || '');
		}).join('\n') || '（无日志）';
	}

	document.addEventListener('DOMContentLoaded', function () {
		var btn = document.querySelector('.btn-debug-node');
		if (btn) btn.addEventListener('click', openDrawer);
	});
	window.gfOpenNodeDebug = openDrawer;
})();
