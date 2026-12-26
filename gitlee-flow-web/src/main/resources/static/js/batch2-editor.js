/* 第二批编辑器注入：选择器测试面板 + robots 提示 + 凭据下拉（独立文件，降低与 editor.js 的冲突） */
(function(){
  function init(){
  function esc(v){return String(v==null?'':v).replace(/[&<>"]/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c];});}
  var style=document.createElement('style');
  style.textContent=
   '.gf-b2-btn{cursor:pointer}'+
   '#gf-b2-panel{position:fixed;top:0;right:0;width:520px;max-width:94vw;height:100vh;background:#fff;z-index:9999;box-shadow:-8px 0 30px rgba(15,23,42,.18);display:none;flex-direction:column;font-size:13px;color:#0f172a}'+
   '#gf-b2-panel.open{display:flex}'+
   '.gf-b2-head{display:flex;align-items:center;justify-content:space-between;padding:14px 18px;border-bottom:1px solid #e2e8f0}'+
   '.gf-b2-head h3{margin:0;font-size:16px} .gf-b2-close{cursor:pointer;border:0;background:#f1f5f9;border-radius:8px;padding:6px 12px}'+
   '.gf-b2-body{overflow:auto;padding:16px 18px;flex:1}'+
   '.gf-b2-body label{display:block;font-weight:600;margin:12px 0 6px}'+
   '.gf-b2-body input,.gf-b2-body textarea,.gf-b2-body select{width:100%;box-sizing:border-box;border:1px solid #cbd5e1;border-radius:8px;padding:8px 10px;font:inherit}'+
   '.gf-b2-row{display:flex;gap:10px}.gf-b2-row>*{flex:1}'+
   '.gf-b2-actions{display:flex;gap:10px;margin-top:16px}'+
   '.gf-b2-primary{background:#2563eb;color:#fff;border:0;border-radius:8px;padding:10px 18px;cursor:pointer;font-weight:600}'+
   '.gf-b2-ghost{background:#fff;border:1px solid #cbd5e1;border-radius:8px;padding:10px 14px;cursor:pointer}'+
   '.gf-b2-result{margin-top:16px} .gf-b2-count{font-size:22px;font-weight:800}'+
   '.gf-b2-count.ok{color:#16a34a}.gf-b2-count.zero{color:#dc2626}'+
   '.gf-b2-source{display:inline-block;padding:2px 10px;border-radius:999px;background:#e0e7ff;color:#3730a3;font-weight:700;font-size:12px;margin-left:8px}'+
   '.gf-b2-badge{display:inline-block;padding:2px 10px;border-radius:999px;background:#dcfce7;color:#15803d;font-weight:700}'+
   '.gf-b2-badge.mid{background:#fef9c3;color:#a16207}.gf-b2-badge.low{background:#fee2e2;color:#b91c1c}'+
   '.gf-b2-cand{display:flex;justify-content:space-between;gap:8px;padding:7px 10px;border:1px solid #e2e8f0;border-radius:8px;margin:6px 0;cursor:pointer;background:#f8fafc}'+
   '.gf-b2-cand:hover{border-color:#2563eb} .gf-b2-cand code{word-break:break-all}'+
   '.gf-b2-item{border:1px solid #e2e8f0;border-left:4px solid #f59e0b;border-radius:8px;padding:8px 10px;margin:8px 0;background:#fffbeb}'+
   '.gf-b2-item pre{white-space:pre-wrap;word-break:break-all;margin:6px 0 0;color:#475569;font-size:12px}'+
   '#gf-b2-frame{width:100%;height:220px;border:1px solid #e2e8f0;border-radius:8px;background:#fff}'+
   '.gf-b2-hint{color:#64748b;margin-top:6px;line-height:1.6} .gf-b2-warn{color:#b45309;font-weight:600}';
  document.head.appendChild(style);

  var panel=document.createElement('div'); panel.id='gf-b2-panel';
  panel.innerHTML=
   '<div class="gf-b2-head"><h3>选择器测试</h3><button class="gf-b2-close" id="gf-b2-close">关闭</button></div>'+
   '<div class="gf-b2-body">'+
   '<label>URL（服务端抓取，与 HTML 二选一）</label><input id="gf-b2-url" placeholder="https://example.com/list">'+
   '<div class="gf-b2-hint" id="gf-b2-robots"></div>'+
   '<label>或粘贴 HTML</label><textarea id="gf-b2-html" rows="5" placeholder="<ul><li class=&quot;item&quot;>…</li></ul>"></textarea>'+
   '<label>选择器（CSS 或 XPath）</label><input id="gf-b2-selector" placeholder=".item a  或  //li[@class=\'item\']">'+
   '<div class="gf-b2-row"><div><label>类型</label><select id="gf-b2-type"><option value="auto">自动识别</option><option value="css">CSS</option><option value="xpath">XPath</option></select></div>'+
   '<div><label>预览条数（默认前 3 条）</label><input id="gf-b2-limit" type="number" value="3" min="1" max="50"></div></div>'+
   '<div class="gf-b2-actions"><button class="gf-b2-primary" id="gf-b2-test">测试选择器</button>'+
   '<button class="gf-b2-ghost" id="gf-b2-robots-btn">检查 robots.txt</button></div>'+
   '<div class="gf-b2-result" id="gf-b2-result"></div>'+
   '</div>';
  document.body.appendChild(panel);
  function $(id){return document.getElementById(id);}
  /* 生命周期：无轮询，但有防抖自动测试 + 在途 fetch + MutationObserver。
     关闭面板/切换请求/页面卸载时必须停掉，避免关了还发请求、旧结果回填。 */
  var debounceTimer=null, toolbarTimer=null, testSeq=0;
  var testController=null, robotsController=null, credController=null, observer=null;
  function abortQuietly(c){if(c){try{c.abort();}catch(e){}}}
  function stopRequests(){
    clearTimeout(debounceTimer); debounceTimer=null;
    testSeq++; /* 让已发出的旧结果失效 */
    abortQuietly(testController); testController=null;
    abortQuietly(robotsController); robotsController=null;
  }
  function closePanel(){
    stopRequests();
    var frame=$('gf-b2-frame');
    if(frame)frame.removeAttribute('srcdoc'); /* 停掉高亮 iframe 的子资源加载 */
    panel.classList.remove('open');
  }
  $('gf-b2-close').onclick=closePanel;
  window.addEventListener('pagehide',stopRequests);
  window.addEventListener('beforeunload',function(){
    stopRequests();
    clearTimeout(toolbarTimer); toolbarTimer=null;
    abortQuietly(credController); credController=null;
    if(observer){observer.disconnect(); observer=null;}
  });

  function addToolbarBtn(){
    var ul=document.querySelector('.toolbar-container ul');
    if(!ul||document.querySelector('.gf-b2-btn'))return;
    var li=document.createElement('li'); li.className='gf-b2-btn'; li.textContent='选择器测试';
    li.title='输入 URL/HTML + CSS/XPath，预览匹配结果';
    li.onclick=function(){panel.classList.add('open');};
    ul.appendChild(li);
  }
  addToolbarBtn(); toolbarTimer=setTimeout(addToolbarBtn,800);

  $('gf-b2-robots-btn').onclick=function(){
    var url=$('gf-b2-url').value.trim();
    if(!url){$('gf-b2-robots').innerHTML='<span class="gf-b2-warn">先填 URL 再检查 robots</span>';return;}
    $('gf-b2-robots').textContent='检查中…';
    abortQuietly(robotsController);
    robotsController=('AbortController' in window)?new AbortController():null;
    fetch('gitlee/robots/check?url='+encodeURIComponent(url),
      robotsController?{signal:robotsController.signal}:undefined).then(function(r){return r.json();}).then(function(resp){
      var d=resp.data||{};
      $('gf-b2-robots').innerHTML=(d.allowed?'✓ ':'⚠ ')+esc(d.hint||resp.message||'')+
        (d.crawlDelaySeconds?'（Crawl-delay: '+d.crawlDelaySeconds+'s）':'');
      $('gf-b2-robots').className='gf-b2-hint'+(d.allowed?'':' gf-b2-warn');
    }).catch(function(e){
      if(e&&e.name==='AbortError')return; /* 主动取消（关闭/卸载/切换）不报错 */
      $('gf-b2-robots').textContent='robots 检查失败: '+e.message;
    });
  };

  /* 前端兜底截断（服务端已截断并标注；此处防旧响应/异常大字段撑爆 DOM） */
  function capText(v,max){
    v=String(v==null?'':v);
    return v.length>max?{text:v.slice(0,max)+'…[已截断]',truncated:true}:{text:v,truncated:false};
  }
  function runTest(){
    var seq=++testSeq;
    abortQuietly(testController); /* 切换到新一次测试时取消上一次在途请求 */
    var body={url:$('gf-b2-url').value.trim(),html:$('gf-b2-html').value,
      selector:$('gf-b2-selector').value.trim(),type:$('gf-b2-type').value,
      limit:parseInt($('gf-b2-limit').value,10)||3};
    if(!body.selector){alert('请填写选择器');return;}
    var box=$('gf-b2-result'); box.innerHTML='测试中…';
    testController=('AbortController' in window)?new AbortController():null;
    var fetchOpts={method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)};
    if(testController)fetchOpts.signal=testController.signal;
    fetch('gitlee/selector/test',fetchOpts)
    .then(function(r){return r.json();}).then(function(resp){
      if(seq!==testSeq)return; /* 防抖后只认最新一次结果 */
      if(resp.code!==1){box.innerHTML='<span class="gf-b2-warn">失败：'+esc(resp.message)+'</span>';return;}
      var d=resp.data, st=d.stability||{};
      var badge=st.grade==='高'?'':(st.grade==='中'?' mid':' low');
      var sourceLabel=d.sourceLabel||(body.html&&body.html.trim()?'粘贴 HTML':'URL 抓取');
      var html='<div><span class="gf-b2-count '+(d.count>0?'ok':'zero')+'">'+d.count+'</span> 个匹配（'+esc(d.type)+'） '+
        '<span class="gf-b2-badge'+badge+'">稳定性 '+esc(st.grade)+' · '+st.score+' 分</span>'+
        '<span class="gf-b2-source">来源：'+esc(sourceLabel)+'</span></div>'+
        (d.source==='url'&&d.finalUrl?'<div class="gf-b2-hint">'+esc(d.finalUrl)+'</div>':'');
      if(d.sourceTruncated)html+='<div class="gf-b2-hint gf-b2-warn">来源 HTML 过大，已截断后测试（原 '+(d.sourceChars||'?')+' 字符），匹配结果可能不完整。</div>';
      if(st.hints&&st.hints.length)html+='<div class="gf-b2-hint">'+st.hints.map(esc).join('；')+'</div>';
      if(d.candidates&&d.candidates.length){
        html+='<label>候选选择器（点击填入）</label>'+d.candidates.slice(0,20).map(function(c){
          return '<div class="gf-b2-cand" data-sel="'+esc(capText(c.selector,300).text)+'" data-type="'+esc(c.type)+'"><code>'+esc(capText(c.selector,300).text)+'</code><span>匹配 '+c.count+' · '+c.score+'分</span></div>';
        }).join('');
      }
      /* 高亮片段：服务端已白名单清理；前端再兜底截断总量，且只进 sandbox="" iframe
         （禁脚本/同源/表单/顶层跳转）+ CSP default-src 'none'，绝不直接插入主 DOM。 */
      var highlight=capText(d.highlightHtml||'',60000);
      var highlightTruncated=!!d.highlightTruncated||highlight.truncated;
      html+='<label>高亮片段预览'+(highlightTruncated?'（已截断'+(d.highlightShown!=null?'，显示前 '+d.highlightShown+' 条':'')+'）':'')+
        '</label><iframe id="gf-b2-frame" sandbox="" referrerpolicy="no-referrer" title="选择器高亮预览"></iframe>';
      var preview=(d.items||[]).slice(0,3);
      html+='<label>提取文本预览（前 '+preview.length+' 条'+(d.count>preview.length?'，共 '+d.count+' 条匹配':'')+'）</label>'+preview.map(function(it){
        var text=capText(it.text,500), raw=capText(it.html,2000);
        var marks=[];
        if(it.textTruncated||text.truncated)marks.push('文本已截断');
        if(it.htmlTruncated||raw.truncated)marks.push('HTML 已截断');
        if(it.attrsTruncated)marks.push('属性已截断');
        return '<div class="gf-b2-item"><b>#'+it.index+' &lt;'+esc(it.tag)+'&gt;</b> '+esc(text.text)+
          (marks.length?' <span class="gf-b2-warn">（'+marks.join('、')+'）</span>':'')+
          (raw.text?'<pre>'+esc(raw.text)+'</pre>':'')+'</div>';
      }).join('');
      if(!d.count)html+='<div class="gf-b2-hint">无匹配：检查选择器，或页面需要登录态/JS 渲染（可改用渲染节点抓取后再粘贴 HTML 测试）。</div>';
      box.innerHTML=html;
      var frame=$('gf-b2-frame');
      if(frame)frame.srcdoc='<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; style-src \'unsafe-inline\'; img-src http: https:">'+
        '<style>.gf-hl{outline:2px solid #f59e0b;background:#fffbeb;margin:8px;padding:8px;border-radius:6px}body{font-family:sans-serif;font-size:13px}</style>'+highlight.text;
      box.querySelectorAll('.gf-b2-cand').forEach(function(el){
        el.onclick=function(){$('gf-b2-selector').value=el.getAttribute('data-sel');$('gf-b2-type').value=el.getAttribute('data-type');};
      });
    }).catch(function(e){
      if(e&&e.name==='AbortError')return; /* 关闭/卸载/切换触发的取消不报错、不回填 */
      if(seq===testSeq)box.innerHTML='<span class="gf-b2-warn">请求失败：'+esc(e.message)+'</span>';
    });
  }
  $('gf-b2-test').onclick=runTest;
  /* 防抖 300ms：选择器/URL/HTML/类型变化后自动测试（选择器与来源齐备、且面板打开时） */
  function scheduleTest(){
    clearTimeout(debounceTimer);
    if(!panel.classList.contains('open'))return;
    debounceTimer=setTimeout(function(){
      if(!panel.classList.contains('open'))return;
      var sel=$('gf-b2-selector').value.trim();
      var hasSource=$('gf-b2-html').value.trim()||/^https?:\/\/.+\..+/.test($('gf-b2-url').value.trim());
      if(sel&&hasSource)runTest();
    },300);
  }
  ['gf-b2-selector','gf-b2-url','gf-b2-html','gf-b2-limit'].forEach(function(id){
    $(id).addEventListener('input',scheduleTest);
  });
  $('gf-b2-type').addEventListener('change',scheduleTest);

  /* 凭据下拉：给节点属性 credential 输入框挂 datalist（凭据名称） */
  var dl=document.createElement('datalist'); dl.id='gf-credential-list'; document.body.appendChild(dl);
  credController=('AbortController' in window)?new AbortController():null;
  fetch('gitlee/credentials',credController?{signal:credController.signal}:undefined)
  .then(function(r){return r.json();}).then(function(resp){
    var items=(resp.data&&resp.data.items)||[];
    dl.innerHTML=items.map(function(c){return '<option value="'+esc(c.name)+'">'+esc(c.domain||'')+' '+esc(c.expiryStatus)+'</option>';}).join('');
  }).catch(function(){});
  /* Observer 服务整个编辑器（节点属性面板），不随选择器面板关闭而停；页面卸载时 disconnect。 */
  observer=new MutationObserver(function(){
    document.querySelectorAll('input[name="credential"]:not([list])').forEach(function(inp){inp.setAttribute('list','gf-credential-list');});
  });
  observer.observe(document.body,{childList:true,subtree:true});
  }
  if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',init);else init();
})();
