/* AI 编辑器集成：工具栏「AI 生成」弹窗（自然语言 -> 流程 XML，人工确认后加载画布）
   + AI 节点属性表单按模式显隐类别/字段行。独立文件，降低与 editor.js 的冲突。
   后端：POST ai/generate-flow {description}
         -> JsonBean{ code, message, data:{ mode, flowName, xml, nodes, explanation, warnings } }
   加载复用 editor.js 现有方式：editor.setXML(xml) + editor.onSelectedCell()
   （与 XML 编辑框 input 时的加载路径一致）。 */
(function(){
  function esc(v){
    return String(v == null ? '' : v).replace(/[&<>"']/g, function(c){
      return { '&' : '&amp;', '<' : '&lt;', '>' : '&gt;', '"' : '&quot;', "'" : '&#39;' }[c];
    });
  }

  var style = document.createElement('style');
  style.textContent =
    '.gf-ai-wrap{padding:16px 18px 6px;font-size:13px;color:#0f172a;max-height:72vh;overflow:auto}' +
    '.gf-ai-wrap label{display:block;font-weight:600;margin:0 0 6px}' +
    '.gf-ai-wrap textarea{width:100%;box-sizing:border-box;border:1px solid #cbd5e1;border-radius:8px;padding:9px 11px;font:inherit;resize:vertical}' +
    '.gf-ai-wrap textarea:focus{outline:none;border-color:#9333ea;box-shadow:0 0 0 3px rgba(147,51,234,.15)}' +
    '.gf-ai-examples{display:flex;flex-wrap:wrap;gap:6px;margin:8px 0 2px}' +
    '.gf-ai-example{border:1px solid #e9d5ff;background:#faf5ff;color:#7e22ce;border-radius:999px;padding:3px 10px;cursor:pointer;font-size:12px}' +
    '.gf-ai-example:hover{border-color:#9333ea}' +
    '.gf-ai-hint{color:#64748b;line-height:1.6;margin-top:8px}' +
    '.gf-ai-actions{display:flex;gap:10px;justify-content:flex-end;margin:14px 0 12px}' +
    '.gf-ai-primary{background:#9333ea;color:#fff;border:0;border-radius:8px;padding:9px 18px;cursor:pointer;font-weight:600}' +
    '.gf-ai-primary:disabled{background:#d8b4fe;cursor:not-allowed}' +
    '.gf-ai-ghost{background:#fff;border:1px solid #cbd5e1;border-radius:8px;padding:9px 14px;cursor:pointer}' +
    '.gf-ai-ghost:disabled{color:#94a3b8;cursor:not-allowed}' +
    '.gf-ai-result{border:1px solid #e9d5ff;background:#fdfaff;border-radius:10px;padding:12px 14px;margin-top:4px}' +
    '.gf-ai-result h4{margin:0 0 8px;font-size:14px}' +
    '.gf-ai-mode{display:inline-block;padding:2px 10px;border-radius:999px;font-weight:700;font-size:12px;background:#f3e8ff;color:#7e22ce}' +
    '.gf-ai-mode.local{background:#fef9c3;color:#a16207}' +
    '.gf-ai-chain{display:flex;flex-wrap:wrap;align-items:center;gap:6px;margin:10px 0}' +
    '.gf-ai-node{border:1px solid #e9d5ff;background:#fff;border-radius:8px;padding:4px 10px;font-weight:600}' +
    '.gf-ai-arrow{color:#a855f7;font-weight:700}' +
    '.gf-ai-explain{color:#334155;line-height:1.7;white-space:pre-wrap;word-break:break-word}' +
    '.gf-ai-warnings{margin:10px 0 0;padding:9px 12px 9px 28px;background:#fffbeb;border:1px solid #fde68a;border-radius:8px;color:#92400e;line-height:1.7}' +
    '.gf-ai-error{margin-top:10px;padding:9px 12px;background:#fef2f2;border:1px solid #fecaca;border-radius:8px;color:#b91c1c;line-height:1.6}' +
    '.gf-ai-xml{margin-top:10px} .gf-ai-xml summary{cursor:pointer;color:#7e22ce;font-weight:600}' +
    '.gf-ai-xml pre{max-height:220px;overflow:auto;background:#0f172a;color:#e2e8f0;border-radius:8px;padding:10px;font-size:11px;line-height:1.5;white-space:pre-wrap;word-break:break-all}';
  document.head.appendChild(style);

  /* ---------- AI 节点表单：按 ai-mode 显隐类别/字段行（隐藏字段仍参与序列化，值不丢） ---------- */
  function applyAiModeRows(){
    var sel = document.querySelector('.properties-container select[name="ai-mode"]');
    if(!sel) return;
    var mode = sel.value || 'classify';
    var rows = document.querySelectorAll('.properties-container [data-ai-modes]');
    for(var i = 0; i < rows.length; i++){
      var disp = rows[i].getAttribute('data-ai-modes') === mode ? '' : 'none';
      if(rows[i].style.display !== disp) rows[i].style.display = disp;
    }
  }
  function initAiModeRows(){
    var box = document.querySelector('.properties-container');
    if(box && window.MutationObserver){
      /* 只观察属性面板子树（画布拖拽的 DOM 变化不在此范围）；display 变化是属性变更，不会自触发 */
      new MutationObserver(applyAiModeRows).observe(box, { childList : true, subtree : true });
    }
    applyAiModeRows();
  }
  if(document.readyState === 'loading') document.addEventListener('DOMContentLoaded', initAiModeRows);
  else initAiModeRows();
  try{
    /* 带 lay-filter 的 select：自行序列化兜底（与 editor.js 通用 select 处理重复执行也幂等） */
    layui.form.on('select(aiMode)', function(){
      applyAiModeRows();
      if(typeof serializeForm === 'function') serializeForm();
    });
  }catch(e){ /* layui 未就绪时靠 MutationObserver 显隐，序列化仍走 editor.js 通用处理 */ }

  /* ---------- 「AI 生成」弹窗 ---------- */
  var EXAMPLES = [
    '抓取 https://example.com/news 列表页的标题和链接，清洗去重后输出',
    '调用 JSON 接口提取商品名称和价格，导出为 CSV 文件',
    '抓取博客文章标题，用 AI 分类后通过 Webhook 通知'
  ];

  function modeInfo(mode){
    var m = String(mode == null ? '' : mode).toLowerCase();
    if(m.indexOf('local') > -1 || m.indexOf('rule') > -1 || m.indexOf('本地') > -1 || m.indexOf('规则') > -1){
      return { text : '本地规则', cls : ' local', hint : '未配置大模型密钥时由本地规则兜底生成，效果有限，请重点核对节点配置。' };
    }
    if(/(^|[-_\s])(llm|ai|gpt|openai|model)([-_\s]|$)/.test(m) || m.indexOf('大模型') > -1 || m.indexOf('模型') > -1){
      return { text : '大模型', cls : '', hint : '' };
    }
    return { text : mode ? String(mode) : '未知', cls : '', hint : '' };
  }
  function nodeLabel(n){
    if(n == null) return '节点';
    if(typeof n === 'string') return n;
    return n.title || n.name || n.label || n.shape || '节点';
  }
  function warningText(w){
    if(w == null) return '';
    if(typeof w === 'string') return w;
    return w.message || w.text || w.warning || String(w);
  }

  function openAiGenerate(){
    if(typeof editor === 'undefined' || !editor || typeof editor.setXML !== 'function'){
      layui.layer.msg('编辑器尚未初始化，请稍后再试');
      return;
    }
    var seq = 0;                 /* 只认最新一次生成结果 */
    var controller = null;       /* 在途请求，关闭弹窗/重新生成时取消 */
    var result = null;           /* 最近一次生成结果 {mode,flowName,xml,nodes,explanation,warnings} */
    function abortQuietly(){ if(controller){ try{ controller.abort(); }catch(e){} controller = null; } }

    var examplesHtml = EXAMPLES.map(function(t, i){
      return '<button type="button" class="gf-ai-example" data-i="' + i + '">' + esc(t) + '</button>';
    }).join('');
    var layerIndex = layui.layer.open({
      type : 1,
      title : '✦ AI 生成流程',
      area : ['660px', 'auto'],
      maxHeight : Math.max(360, window.innerHeight - 40),
      content :
        '<div class="gf-ai-wrap">' +
          '<label for="gf-ai-desc">用一句话描述你想抓什么、怎么处理、结果去哪</label>' +
          '<textarea id="gf-ai-desc" rows="4" maxlength="2000" placeholder="如：抓取 https://example.com/list 的商品名称和价格，去重后导出 CSV"></textarea>' +
          '<div class="gf-ai-examples">' + examplesHtml + '</div>' +
          '<div class="gf-ai-hint">生成结果先预览（模式 / 节点链 / 说明 / 警告），人工确认后才加载到画布；未配置大模型密钥时使用本地规则兜底。Ctrl+Enter 快速生成。</div>' +
          '<div id="gf-ai-out"></div>' +
          '<div class="gf-ai-actions">' +
            '<button type="button" class="gf-ai-ghost" id="gf-ai-close">关闭</button>' +
            '<button type="button" class="gf-ai-ghost" id="gf-ai-load" disabled>加载到画布</button>' +
            '<button type="button" class="gf-ai-primary" id="gf-ai-gen">生成预览</button>' +
          '</div>' +
        '</div>',
      end : function(){ seq++; abortQuietly(); }
    });

    var $desc = document.getElementById('gf-ai-desc');
    var $out = document.getElementById('gf-ai-out');
    var $gen = document.getElementById('gf-ai-gen');
    var $load = document.getElementById('gf-ai-load');
    $desc.focus();

    var exampleBtns = document.querySelectorAll('.gf-ai-example');
    for(var i = 0; i < exampleBtns.length; i++){
      exampleBtns[i].onclick = function(){
        $desc.value = EXAMPLES[parseInt(this.getAttribute('data-i'), 10)] || '';
        $desc.focus();
      };
    }
    document.getElementById('gf-ai-close').onclick = function(){ layui.layer.close(layerIndex); };
    $desc.addEventListener('keydown', function(e){
      if(e.key === 'Enter' && (e.ctrlKey || e.metaKey)){ e.preventDefault(); generate(); }
      e.stopPropagation(); /* 避免触发编辑器全局快捷键/属性表单序列化 */
    });
    $desc.addEventListener('keyup', function(e){ e.stopPropagation(); });

    function setBusy(busy){
      $gen.disabled = busy;
      $gen.textContent = busy ? '生成中…' : '生成预览';
      $load.disabled = busy || !(result && result.xml);
    }
    function showError(msg){
      $out.innerHTML = '<div class="gf-ai-error">' + esc(msg) + '</div>';
    }
    function renderResult(d){
      var info = modeInfo(d.mode);
      var nodes = Array.isArray(d.nodes) ? d.nodes : [];
      var chain = nodes.length
        ? '<div class="gf-ai-chain">' + nodes.map(function(n){
            return '<span class="gf-ai-node">' + esc(nodeLabel(n)) + '</span>';
          }).join('<span class="gf-ai-arrow">→</span>') + '</div>'
        : '';
      var warnings = (Array.isArray(d.warnings) ? d.warnings : []).map(warningText).filter(Boolean);
      var warnHtml = warnings.length
        ? '<ul class="gf-ai-warnings">' + warnings.map(function(w){ return '<li>' + esc(w) + '</li>'; }).join('') + '</ul>'
        : '';
      var xml = typeof d.xml === 'string' ? d.xml : '';
      var xmlPreview = xml.length > 8000 ? xml.slice(0, 8000) + '\n…[预览已截断，加载时使用完整 XML]' : xml;
      $out.innerHTML =
        '<div class="gf-ai-result">' +
          '<h4>' + esc(d.flowName || 'AI 生成流程') +
            ' <span class="gf-ai-mode' + info.cls + '">' + esc(info.text) + '</span></h4>' +
          chain +
          (d.explanation ? '<div class="gf-ai-explain">' + esc(d.explanation) + '</div>' : '') +
          (info.hint ? '<div class="gf-ai-hint">' + esc(info.hint) + '</div>' : '') +
          warnHtml +
          (xml ? '<details class="gf-ai-xml"><summary>查看生成的 XML</summary><pre>' + esc(xmlPreview) + '</pre></details>'
               : '<div class="gf-ai-error">服务端未返回流程 XML，无法加载到画布。</div>') +
        '</div>';
    }

    function generate(){
      var description = $desc.value.trim();
      if(!description){
        layui.layer.msg('先输入流程描述');
        $desc.focus();
        return;
      }
      var mySeq = ++seq;
      abortQuietly();
      result = null;
      $out.innerHTML = '';
      setBusy(true);
      controller = ('AbortController' in window) ? new AbortController() : null;
      var opts = {
        method : 'POST',
        headers : { 'Content-Type' : 'application/json' },
        body : JSON.stringify({ description : description })
      };
      if(controller) opts.signal = controller.signal;
      fetch('ai/generate-flow', opts).then(function(r){
        return r.text().then(function(t){
          var resp;
          try{ resp = JSON.parse(t); }
          catch(e){ throw new Error('服务端返回非 JSON（HTTP ' + r.status + '），AI 接口可能尚未就绪'); }
          if(resp.code !== 1) throw new Error(resp.message || ('生成失败（HTTP ' + r.status + '）'));
          return resp.data || {};
        });
      }).then(function(d){
        if(mySeq !== seq) return; /* 已关闭或已重新生成，旧结果不回填 */
        result = d;
        renderResult(d);
        setBusy(false);
      }).catch(function(e){
        if(e && e.name === 'AbortError') return; /* 关闭/重新生成触发的取消不报错 */
        if(mySeq !== seq) return;
        result = null;
        showError('生成失败：' + (e && e.message ? e.message : e));
        setBusy(false);
      });
    }
    $gen.onclick = generate;

    $load.onclick = function(){
      if(!result || typeof result.xml !== 'string' || result.xml.trim().charAt(0) !== '<'){
        layui.layer.msg('没有可加载的流程 XML，请先生成预览');
        return;
      }
      var name = result.flowName ? '「' + result.flowName + '」' : 'AI 生成的流程';
      layui.layer.confirm(
        '将' + name + '加载到画布，会覆盖当前画布内容，未保存的修改将丢失。确定加载？',
        { title : '确认覆盖画布', btn : ['覆盖加载', '取消'] },
        function(confirmIndex){
          layui.layer.close(confirmIndex);
          try{
            editor.setXML(result.xml);
            editor.onSelectedCell();
            /* 切回图形化视图（与工具栏「图形化编辑」一致） */
            var xmlBox = document.querySelector('.xml-container');
            var canvasBox = document.querySelector('.editor-container');
            if(xmlBox) xmlBox.style.display = 'none';
            if(canvasBox) canvasBox.style.display = '';
          }catch(e){
            layui.layer.msg('加载到画布失败：' + (e && e.message ? e.message : e) + '，请检查 XML 后重试');
            return;
          }
          layui.layer.close(layerIndex);
          layui.layer.msg('已加载到画布，请逐个检查节点配置（URL/选择器/变量）后再保存', { time : 2600 });
        }
      );
    };
  }

  /* 工具栏按钮在 editor.html 静态声明；事件委托绑定，不依赖 editor 初始化时序 */
  document.addEventListener('click', function(e){
    var t = e.target;
    while(t && t !== document){
      if(t.classList && t.classList.contains('btn-ai-generate')){ openAiGenerate(); return; }
      t = t.parentNode;
    }
  });
})();
