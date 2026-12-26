/* 第二批：仪表盘/告警中心凭据到期提醒横幅（独立注入；无到期项时不显示） */
(function(){
  function esc(v){return String(v==null?'':v).replace(/[&<>"]/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c];});}
  fetch('gitlee/credentials/expiry').then(function(r){return r.json();}).then(function(resp){
    var d=resp.data||{};
    if(!d.expiredCount&&!d.expiringCount)return;
    var page=document.querySelector('.gf-page'); if(!page)return;
    var banner=document.createElement('div');
    banner.style.cssText='padding:13px 16px;margin:0 0 14px;border-radius:12px;background:#fffbeb;border:1px solid #fde68a;border-left:5px solid #f59e0b;font-size:13px;line-height:1.7';
    banner.innerHTML='<b>⚠ 登录凭据到期提醒</b>：'+
      (d.expiredCount?'已过期 <b style="color:#b91c1c">'+d.expiredCount+'</b> 个；':'')+
      (d.expiringCount?d.warnDays+' 天内到期 <b>'+d.expiringCount+'</b> 个；':'')+
      (d.items||[]).map(function(c){return esc(c.name)+'（'+esc(c.expiresAt)+(c.expiryStatus==='expired'?'，已过期':'，剩余 '+c.daysLeft+' 天')+'）';}).join('、')+
      ' <a href="credentials.html" style="color:#2563eb;font-weight:600">去更新登录态 →</a>';
    var head=page.querySelector('.gf-page-head');
    if(head&&head.nextSibling)page.insertBefore(banner,head.nextSibling);else page.insertBefore(banner,page.firstChild);
  }).catch(function(){});
})();
