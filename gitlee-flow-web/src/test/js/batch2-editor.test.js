/* 选择器测试面板前端静态测试（无 DOM 环境）：node gitlee-flow-web/src/test/js/batch2-editor.test.js
   覆盖：高亮只进 sandbox iframe + CSP、前端截断兜底与标注、
   关闭/切换/卸载时停止防抖与在途请求（abort/clearTimeout/observer.disconnect）。 */
'use strict';
const fs = require('fs');
const path = require('path');
const src = fs.readFileSync(
  path.join(__dirname, '../../main/resources/static/js/batch2-editor.js'), 'utf8');

let failures = 0;
function ok(cond, msg) {
  if (!cond) { failures++; console.error('FAIL: ' + msg); }
  else console.log('ok: ' + msg);
}

// 高亮 XSS：sandbox=""（禁脚本/同源/表单/顶层跳转）+ CSP + no-referrer，且不直接拼进主 DOM
ok(src.includes('sandbox=""'), 'highlight iframe sandbox=""');
ok(src.includes('referrerpolicy="no-referrer"'), 'highlight iframe no-referrer');
ok(src.includes("default-src \\'none\\'"), 'srcdoc CSP default-src none');
ok(/frame\.srcdoc=/.test(src) && src.includes('highlight.text'), 'highlight goes to iframe srcdoc');
ok(!/box\.innerHTML=[^;]*highlightHtml/.test(src), 'highlightHtml not inserted into main DOM');
ok(!/\.innerHTML=[^;]*d\.highlightHtml/.test(src), 'raw highlightHtml never assigned to innerHTML');

// 大预览前端截断兜底 + 标注
ok(src.includes('capText(d.highlightHtml'), 'highlight capped client-side');
ok(src.includes('60000'), 'highlight cap 60000');
ok(src.includes('capText(it.text,500)') && src.includes('capText(it.html,2000)'), 'item text/html capped');
ok(src.includes('d.sourceTruncated') && src.includes('来源 HTML 过大'), 'source truncation labelled');
ok(src.includes('d.highlightTruncated') && src.includes('已截断'), 'highlight truncation labelled');
ok(src.includes('it.textTruncated') && src.includes('it.htmlTruncated'), 'item truncation labelled');
ok(src.includes('.slice(0,3)'), 'text preview limited to 3 items');
ok(src.includes('.slice(0,20)'), 'candidates limited to 20');

// 生命周期：关闭/切换/卸载停止
ok(src.includes("addEventListener('beforeunload'"), 'beforeunload cleanup');
ok(src.includes("addEventListener('pagehide'"), 'pagehide cleanup');
ok(src.includes('clearTimeout(debounceTimer)'), 'debounce cleared on stop');
ok(src.includes('clearTimeout(toolbarTimer)'), 'toolbar timer cleared on unload');
ok(src.includes('observer.disconnect()'), 'MutationObserver disconnected on unload');
ok((src.match(/\.abort\(\)/g) || []).length >= 1 && src.includes('abortQuietly(testController)'),
  'in-flight selector test aborted');
ok(src.includes('abortQuietly(robotsController)') && src.includes('abortQuietly(credController)'),
  'robots/credentials fetches aborted');
ok(src.includes('signal:testController.signal') || src.includes('fetchOpts.signal=testController.signal'),
  'selector fetch carries abort signal');
ok(src.includes("e.name==='AbortError'"), 'AbortError swallowed (no error refill)');
ok(src.includes('closePanel') && src.includes("removeAttribute('srcdoc')"),
  'closing panel stops requests and iframe loads');
ok(src.includes("panel.classList.contains('open')"), 'debounce only fires while panel open');
ok(!/setInterval\s*\(/.test(src), 'no polling interval in selector UI');

if (failures) { console.error(failures + ' FAILURES'); process.exit(1); }
console.log('ALL PASS');
