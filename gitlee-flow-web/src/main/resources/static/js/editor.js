var $ = layui.$;
var editor;
var flows;
var cms = [];
// 节点图标：SVG 色片 + 线性图标（data URI，画布与节点栏共用）
function gfNodeIcon(bg,fg,path){
	var svg = '<svg xmlns="http://www.w3.org/2000/svg" width="96" height="96" viewBox="0 0 96 96">'
		+ '<rect x="4" y="4" width="88" height="88" rx="24" fill="'+bg+'"/>'
		+ '<g fill="none" stroke="'+fg+'" stroke-width="5" stroke-linecap="round" stroke-linejoin="round" transform="translate(24,24) scale(2)">'+path+'</g></svg>';
	return 'data:image/svg+xml;base64,'+btoa(unescape(encodeURIComponent(svg)));
}
var GF_ICONS = {
	start:      gfNodeIcon('#dcfce7','#16a34a','<polygon points="7 4 20 12 7 20 7 4" fill="#16a34a" stroke="none"/>'),
	request:    gfNodeIcon('#dbeafe','#2563eb','<circle cx="12" cy="12" r="10"/><path d="M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20"/><path d="M2 12h20"/>'),
	variable:   gfNodeIcon('#ede9fe','#7c3aed','<path d="m16 18 6-6-6-6"/><path d="m8 6-6 6 6 6"/>'),
	output:     gfNodeIcon('#fef3c7','#d97706','<path d="M12 15V3"/><path d="m7 8 5-5 5 5"/><path d="M5 15H4a2 2 0 0 0-2 2v2a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-2a2 2 0 0 0-2-2h-1"/>'),
	executeSql: gfNodeIcon('#cffafe','#0891b2','<ellipse cx="12" cy="5" rx="9" ry="3"/><path d="M3 5v14a9 3 0 0 0 18 0V5"/><path d="M3 12a9 3 0 0 0 18 0"/>'),
	function:   gfNodeIcon('#fce7f3','#db2777','<path d="M18 4h-2a4 4 0 0 0-4 4v12"/><path d="M8 8h8"/>'),
	process:    gfNodeIcon('#e2e8f0','#475569','<rect x="3" y="3" width="6" height="6" rx="1.5"/><rect x="15" y="15" width="6" height="6" rx="1.5"/><path d="M6 9v4a2 2 0 0 0 2 2h7"/>'),
	jsonApi:    gfNodeIcon('#ccfbf1','#0d9488','<path d="M8 3H7a2 2 0 0 0-2 2v4a2 2 0 0 1-2 2 2 2 0 0 1 2 2v4a2 2 0 0 0 2 2h1"/><path d="M16 3h1a2 2 0 0 1 2 2v4a2 2 0 0 0 2 2 2 2 0 0 0-2 2v4a2 2 0 0 1-2 2h-1"/>'),
	transform:  gfNodeIcon('#ffedd5','#ea580c','<path d="M4 7h11"/><path d="m11 3 4 4-4 4"/><path d="M20 17H9"/><path d="m13 13-4 4 4 4"/>'),
	webhook:    gfNodeIcon('#e0e7ff','#4f46e5','<path d="M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71"/><path d="M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71"/>'),
	render:     gfNodeIcon('#ffe4e6','#e11d48','<rect x="2" y="4" width="20" height="16" rx="2"/><path d="M2 9h20"/><circle cx="5.5" cy="6.5" r="0.5" fill="#e11d48"/><path d="m10 12 5 3-5 3z"/>'),
	dedup:      gfNodeIcon('#fef9c3','#ca8a04','<path d="M12 3v3"/><path d="M12 18v3"/><path d="m5 8 4 4-4 4"/><path d="m19 8-4 4 4 4"/>'),
	export:     gfNodeIcon('#dcfce7','#15803d','<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><path d="m7 10 5 5 5-5"/><path d="M12 15V3"/>'),
	ai:         gfNodeIcon('#f3e8ff','#9333ea','<path d="M11 4l1.7 4.6 4.6 1.7-4.6 1.7L11 16.6l-1.7-4.6L4.7 10.3l4.6-1.7z"/><path d="M18.5 14.5l.9 2.1 2.1.9-2.1.9-.9 2.1-.9-2.1-2.1-.9 2.1-.9z"/><path d="M18.5 3v3"/><path d="M17 4.5h3"/>')
};
function renderCodeMirror(){
	cms = [];
	$('[codemirror]').each(function(){
		var $dom = $(this);
		if($dom.attr("rendered") == 'true'){
			return;
		}
		$dom.attr("rendered",true)
		var cm = CodeMirror(this,{
			mode : 'gitleeflow',	//语法
			theme : 'idea',	//设置样式
			placeholder : $dom.attr("placeholder"),
			value : $dom.attr('data-value') || '',
			scrollbarStyle : 'null',	//隐藏滚动条
		});
		initHint(cm);
		cm.on('change',function(){
			//cm.closeHint();
			//cm.showHint();
			$dom.attr('data-value',cm.getValue());
			serializeForm();
		});
		cms.push(cm);
	});
}
function serializeForm(){
	var cell = editor.getSelectedCell();
	var shape = cell.data.get('shape');
	cell.data.reset({});
	$.each($(".properties-container form").serializeArray(),function(index,item){
		var name = item.name;
		var value = item.value;
		if($(".properties-container form *[name="+name+"].array").length > 0){
			var array = cell.data.get(name) || [];
			array.push(value);
			cell.data.set(name,array);
		}else{
			cell.data.set(name,value);	
		}
	});
	$(".properties-container form [codemirror]").each(function(){
		var $dom = $(this);
		var name = $dom.attr('codemirror');
		var value = $dom.attr('data-value');
		if($dom.hasClass("array")){
			var array = cell.data.get(name) || [];
			array.push(value);
			cell.data.set(name,array);
		}else{
			cell.data.set(name,value);
		}
	});
	$(".properties-container form [lay-skin=switch]").each(function(){
		cell.data.set(this.value,$(this).is(":checked") ? '1': '0');
	});
	cell.data.set('shape',shape);
}
$(function(){
	$.ajax({
		url : 'gitlee/other',
		type : 'post',
		data : {
			id : getQueryString('id')
		},
		dataType : 'json',
		success : function(others){
			flows = others;
		}
	})
	$.ctrl = function(key, callback, args) {
	    var isCtrl = false;
	    $(document).keydown(function(e) {
	        if(!args) args=[];
	        if(e.keyCode == 17) isCtrl = true;
	        if(e.keyCode == key.charCodeAt(0) && isCtrl) {
	            callback.apply(this, args);
	            isCtrl = false;
	            return false;
	        }
	    }).keyup(function(e) {
	        if(e.keyCode == 17) isCtrl = false;
	    });        
	};
	$.ctrl('S', function() {
		Save();
	});
	$.ctrl('Q', function() {
		$(".btn-test").click();
	});
	var resize = $('.resize-container')[0]
	resize.onmousedown = function(e){
	    var startX = e.clientX;
	    resize.left = resize.offsetLeft;
	    var box = $("body")[0];
	    document.onmousemove = function(e){
	      var endX = e.clientX;
	      var moveLen = resize.left + (endX - startX);
	      var maxT = box.clientWidth - resize.offsetWidth;
	      if(moveLen<150) moveLen = 150; 
	      if(moveLen>maxT-150) moveLen = maxT-150;
	      if(box.clientWidth - moveLen < 400 || box.clientWidth - moveLen > 800){
	      	return;
	      }
	      resize.style.left = moveLen + 'px';
	      $(".editor-container").css('right',($('body').width() - moveLen) + 'px')
	      $(".properties-container").width(box.clientWidth - moveLen - 5);
	      $(".xml-container").width($(".main-container").width() - $(".properties-container").width() - $(".sidebar-container").width() + 8);
	    }
	    document.onmouseup = function(evt){
	    	document.onmousemove = null;
	    	document.onmouseup = null; 
	    	resize.releaseCapture && resize.releaseCapture();
	    }
	    resize.setCapture && resize.setCapture();
	    return false;
	  }
	var templateCache = {};
	function loadTemplate(cell,model,callback){
		var cells = model.cells;
		var template = cell.data.get('shape') || 'root';
		if(cell.isEdge()){
			template = 'edge';
		}
		var render = function(){
			layui.laytpl(templateCache[template]).render({
				data : cell.data,
				value : cell.value,
				flows : flows || [],
				model : model
			},function(html){
				$(".properties-container").html(html);
				layui.form.render();
				renderCodeMirror();
				callback&&callback();
			})
		}
		if(templateCache[template]){
			render();
			return;
		}
		$.get('resources/templates/' + template +".html",function(content){
			templateCache[template] = content;
			render();
		});
	}
	if (!mxClient.isBrowserSupported()){
		layui.layer.msg('浏览器不支持!!');
	}else{
		editor = new GitleeEditor({
			element : $('.editor-container')[0],
			selectedCellListener : function(cell){	//选中节点后打开属性面板
				loadTemplate(cell,editor.getModel(),serializeForm);
			}
		});
		//绑定工具条点击事件
		bindToolbarClickAction(editor);
		//加载图形
		loadShapes(editor,$('.sidebar-container')[0]);
		if($('.sidebar-container')[0].scrollWidth>$('.sidebar-container')[0].clientWidth){
			$('.sidebar-container').width($('.sidebar-container').width() + 3);
		}
		//节点面板搜索过滤（按节点名称 / shape 名匹配）
		$('#gf-node-search').on('input',function(){
			var keyword = $.trim(this.value).toLowerCase();
			var visible = 0;
			$('.sidebar-container .gf-node-item').each(function(){
				var hay = (($(this).attr('data-title') || '') + ' ' + ($(this).attr('data-name') || '')).toLowerCase();
				var show = !keyword || hay.indexOf(keyword) > -1;
				$(this).toggle(show);
				if(show) visible++;
			});
			$('#gf-node-empty').toggle(visible == 0);
		}).on('keydown keyup',function(e){
			e.stopPropagation();	//避免触发 Ctrl+S 等全局快捷键与属性表单序列化
		});
		//空画布引导：除开始节点外没有节点时显示
		var updateCanvasGuide = function(){
			var vertices = editor.graph.getChildVertices(editor.graph.getDefaultParent());
			var count = 0;
			for(var i = 0;i < vertices.length;i++){
				var cell = vertices[i];
				if(!(cell.data && cell.data.get && cell.data.get('shape') == 'start')){
					count++;
				}
			}
			$('#gf-canvas-guide').toggle(count == 0);
		};
		editor.graph.getModel().addListener(mxEvent.CHANGE, updateCanvasGuide);
		updateCanvasGuide();
		layui.form.on('switch',function(e){
			serializeForm();
		});
		//节点名称输入框事件
		$("body").on("mousewheel",".layui-tab .layui-tab-title",function(e,delta){
			var $dom = $(this);
			var wheel = e.originalEvent.wheelDelta || -e.originalEvent.detail;
		    var delta = Math.max(-1, Math.min(1, wheel) );
		    e.preventDefault = function(){}
		    if(delta > 0){
		        $dom.scrollLeft($dom.scrollLeft()-60);
			}else{
				$dom.scrollLeft($dom.scrollLeft()+60);
			}
			return false;
		}).on("dblclick",".layui-input-block[codemirror]",function(){
			if($(this).parent().hasClass("layui-layer-content")){
				return;
			}
			layui.layer.open({
				type : 1,
				title : '请输入'+$(this).prev().html()+'表达式',
				content : $(this),
				skin : 'codemirror',
				area : '800px'
			})
		}).on("keyup","input,textarea",function(){
			var $input = $(this);
			if($input.attr('name') == 'value'){
				var cell = editor.getSelectedCell();
				var model = editor.getModel();
				model.beginUpdate();
				try{
					model.execute(new mxCellAttributeChange(cell,'value',$input.val()));
					cell.setValue($input.val());
				}finally{
					model.endUpdate();
				}
			}else{
				serializeForm();
			}
		}).on("click",".editor-form-node .variable-add",function(){
			$(this).parent().parent().before('<div class="layui-form-item layui-form-relative"><i class="layui-icon layui-icon-close variable-remove"></i><label class="layui-form-label">变量名</label><div class="layui-input-block"><input type="text" name="variable-name" placeholder="变量名称" autocomplete="off" class="layui-input array"></div></div><div class="layui-form-item"><label class="layui-form-label">变量值</label><div class="layui-input-block array" codemirror="variable-value" placeholder="请输入变量值"></div></div><hr>');
			renderCodeMirror();
		}).on("click",".editor-form-node .extract-add",function(){
		$(this).parent().parent().before('<div class="layui-form-item layui-form-relative"><i class="layui-icon layui-icon-close extract-remove"></i><label class="layui-form-label">变量名</label><div class="layui-input-block"><input type="text" name="extract-name" placeholder="提取结果存入的变量名" autocomplete="off" class="layui-input array"></div></div><div class="layui-form-item"><label class="layui-form-label">JSONPath</label><div class="layui-input-block"><input type="text" name="extract-path" placeholder="如 $.data.items[0].name" autocomplete="off" class="layui-input array"></div></div><hr>');
		layui.form.render();
}).on("click",".editor-form-node .header-remove,.editor-form-node .parameter-remove,.editor-form-node .variable-remove,.editor-form-node .output-remove,.editor-form-node .extract-remove",function(){	//移除多行
			var $dom = $(this).parent();
			$dom.prev().remove();
			$dom.next().remove();
			$dom.remove();
			serializeForm();
		}).on("click",".editor-form-node .header-add",function(){
			$(this).parent().parent().before('<div class="layui-form-item layui-form-relative"><i class="layui-icon layui-icon-close header-remove"></i><label class="layui-form-label">header名</label><div class="layui-input-block"><input type="text" name="header-name" placeholder="header key" autocomplete="off" class="layui-input array"></div></div><div class="layui-form-item"><label class="layui-form-label">header值</label><div class="layui-input-block array" codemirror="header-value" placeholder="请输入header value"></div></div><hr>');
			renderCodeMirror();
		}).on("click",".editor-form-node .parameter-add",function(){
			$(this).parent().parent().before('<div class="layui-form-item layui-form-relative"><i class="layui-icon layui-icon-close parameter-remove"></i><label class="layui-form-label">参数名</label><div class="layui-input-block"><input type="text" name="parameter-name" placeholder="请输入参数名" autocomplete="off" class="layui-input array"></div></div><div class="layui-form-item"><label class="layui-form-label">参数值</label><div class="layui-input-block array" codemirror="parameter-value" placeholder="请输入参数值"></div></div><hr>');
			renderCodeMirror();
		}).on("click",".editor-form-node .output-add",function(){
			$(this).parent().parent().before('<div class="layui-form-item layui-form-relative"><i class="layui-icon layui-icon-close output-remove"></i><label class="layui-form-label">输出项</label><div class="layui-input-block"><input type="text" name="output-name" placeholder="请输入输出项" autocomplete="off" class="layui-input array"></div></div><div class="layui-form-item"><label class="layui-form-label">输出值</label><div class="layui-input-block array" codemirror="output-value" placeholder="请输入输出值"></div></div><hr>');
			renderCodeMirror();
		}).on("click",".parameter-form-add",function(){
			var html = '';
			html+='<div class="layui-form-item layui-form-relative">';
			html+=	'<i class="layui-icon layui-icon-close parameter-form-remove"></i>';
			html+=	'<label class="layui-form-label">参数名</label>';
			html+=	'<div class="layui-input-block">';
			html+=		'<input type="text" name="parameter-form-name" placeholder="请输入参数名" autocomplete="off" class="layui-input array">';
			html+=	'</div>';
			html+='</div>';
			html+='<div class="layui-form-item">';
			html+=	'<label class="layui-form-label">参数类型</label>';
			html+=	'<div class="layui-input-block">';
			html+=		'<select name="parameter-form-type" lay-filter="formType" class="array">';
			html+=			'<option value="text">text</option>';
			html+=			'<option value="file">file</option>';
			html+=		'</select>';
			html+=	'</div>';
			html+='</div>';
			html+='<div class="layui-form-item" style="display:none;">';
			html+=	'<label class="layui-form-label">文件名</label>';
			html+=	'<div class="layui-input-block array" codemirror="parameter-form-filename" placeholder="请输入文件名">';
			html+=	'</div>';
			html+='</div>';
			html+='<div class="layui-form-item">';
			html+=	'<label class="layui-form-label">参数值</label>';
			html+=	'<div class="layui-input-block array" codemirror="parameter-form-value" placeholder="请输入参数值">';
			html+=	'</div>';
			html+='</div>';
			html+='<hr>';
			$(this).parent().parent().before(html);
			renderCodeMirror();
			layui.form.render();
		}).on("click",".parameter-form-remove",function(){
			var $dom = $(this).parent();
			$dom.next().remove();
			$dom.next().remove();
			$dom.next().remove();
			$dom.next().remove();
			$dom.remove();
			serializeForm();
		});
		layui.form.on('select(bodyType)',function(e){
			var bodyType = $(e.elem).val();
			$(".form-body-raw,.form-body-form-data").hide();
			if(bodyType == 'raw'){
				$(".form-body-raw").show();
			}
			if(bodyType == 'form-data'){
				$(".form-body-form-data").show();
			}
			renderCodeMirror();
			serializeForm();
		});
		layui.form.on('select(formType)',function(e){
			var $select = $(e.elem);
			if($select.val() == 'file'){
				$select.parents(".layui-form-item").next().show();
			}else{
				$select.parents(".layui-form-item").next().hide();
			}
			renderCodeMirror();
			serializeForm();
		})
		layui.element.on('tab',function(){
			for(var i=0;i<cms.length;i++){
				cms[i].refresh();
			}
		})
		layui.form.on('select',serializeForm);
		//loadTemplate('root',graph.getModel().getRoot(),graph);
		var id = getQueryString('id');
		if(id != null){
			editor.importFromUrl('gitlee/xml?id=' +  id);
		}
		updateCanvasGuide();
		editor.onSelectedCell();
	}
	/**
	 * 处理选择事件
	 */
	function processCellEvent(cell,graph){
		if(cell != null){
			if(cell.isEdge()){
				cell.data = cell.data || new JsonProperty();
				loadTemplate('edge',cell,graph);
			}else{
				cell.data = cell.data || new JsonProperty();
				if(cell.data.shape != 'start'){
					loadTemplate(cell.data.object.shape,cell,graph);	
				}
				
			}
		}else{
			loadTemplate('root',graph.getModel().getRoot(),graph);
		}
	}
	
	
	/**
	 * 重置已设表单array（参数、变量、Headers）
	 */
	function resetFormArray(graph,prefix,key){
		var cell = graph.getSelectionCell() || graph.getModel().getRoot();
		var array = [];
		var names = [];
		var values = [];
		$(".editor-form-node input[name="+prefix+"-name]").each(function(){
			names.push(this.value);
		});
		$(".editor-form-node input[name="+prefix+"-value]").each(function(){
			values.push(this.value);
		});
		for(var i=0,len = names.length;i<len;i++){
			array.push({
				name : names[i],
				value : values[i]
			});
		}
		cell.data.set(key,array)
	}
	
	/**
	 * 加载各种图形
	 */

	function loadShapes(editor,container){
		//定义图形
		var shapes = [{
			name : 'start',
			title : '开始',
			image : GF_ICONS.start,
			hidden : true,
			defaultAdd : true
		},{
			name : 'request',
			image : GF_ICONS.request,
			title : '开始抓取'
		},{
			name : 'variable',
			image : GF_ICONS.variable,
			title : '定义变量'
		},{
			name : 'output',
			image : GF_ICONS.output,
			title : '输出'
		},{
			name : 'executeSql',
			image : GF_ICONS.executeSql,
			title : '执行SQL'
		},{
			name : 'function',
			image : GF_ICONS.function,
			title : '执行函数'
		},{
			name : 'process',
			image : GF_ICONS.process,
			title : '子流程'
		}]
		var addShape = function(shape){
			var image = new Image();
			image.src = shape.image;
			image.title = shape.title;
			if(GF_ICONS[shape.name]){ image.src = GF_ICONS[shape.name]; }
			if(shape.hidden){
				
			}else{
				var item = document.createElement('div');
				item.className = 'gf-node-item';
				item.title = shape.title || '';
				item.setAttribute('data-name', shape.name || '');
				item.setAttribute('data-title', shape.title || '');
				var label = document.createElement('span');
				label.textContent = shape.title || shape.name;
				item.appendChild(image);
				item.appendChild(label);
				container.appendChild(item);
			}
			
			if(!shape.disabled){
				editor.addShape(shape.name,shape.title || 'Label',image,shape.defaultAdd);
			}
		}
		for(var i =0,len = shapes.length;i<len;i++){
			addShape(shapes[i]);
		}
		$.ajax({
			url : 'gitlee/shapes',
			type : 'post',
			dataType : 'json',
			async :false,
			success : function(shapeExts){
				for(var i =0,len = shapeExts.length;i<len;i++){
					var shape = shapeExts[i];
					addShape(shape);
					var image = new Image();
					image.src = shape.image;
					image.title = shape.title;
					editor.addShape(shape.name,shape.title || 'Label',image,false);
				}
			}
		})
	}
});

/**
 * 绑定工具条点击事件
 */
function bindToolbarClickAction(editor){
	$(".xml-container textarea").bind('input propertychange',function(){
		editor.setXML($(this).val());
		editor.onSelectedCell();
	})
	$(".toolbar-container").on('click','.btn-delete',function(){
		editor.deleteSelectCells();
	}).on("click",".btn-selectAll",function(){
		editor.execute('selectAll');
	}).on('click',".btn-undo",function(){
		editor.execute('undo');
	}).on('click',".btn-redo",function(){
		editor.execute('redo');
	}).on('click',".btn-cut",function(){
		editor.execute('cut');
	}).on('click',".btn-copy",function(){
		editor.execute('copy');
	}).on('click',".btn-paste",function(){
		editor.execute('paste');
	}).on('click',".btn-rubberband",function(){
		var enabled = !editor.isRubberbandEnabled();
		editor.setRubberbandEnabled(enabled);
		$(this).toggleClass('gf-tool-on', enabled);
		layui.layer.msg(enabled ? '框选已开启：拖拽空白处框选，空格 / 中键拖拽平移' : '框选已关闭：拖拽空白处平移画布', { time : 1600 });
	}).on('click',".btn-console-xml",function(){
		console.log(editor.getXML());
	}).on('click',".btn-edit-xml",function(){
		$(".editor-container").hide();
		$(".xml-container textarea").val(editor.getXML());
		$(".xml-container").show();
	}).on('click',".btn-graphical-xml",function(){
		$(".editor-container").show();
		$(".xml-container").hide();
//		editor.setXML($(".xml-container textarea").val());
//		editor.onSelectedCell();
	}).on('click','.btn-test',function(){
		var LogViewer;
		var tableMap = {};
		var socket;
		var first = true;
		var filterText = '';

		/* ---- 实时进度：nodeStart/nodeEnd/nodeError 高亮画布节点 + 变量面板 ----
		   多线程下同一节点可能并发执行，用计数管理：count>0 才算运行中；
		   出错节点保持红色高亮到重新开始/关闭窗口，方便定位。 */
		var liveNodes = {};	// nodeId -> { name, count, error }
		var liveLast = null;	// { name, status, variables } 最近一次节点事件
		var liveFinished = false;
		function escHtml(v){
			return String(v == null ? '' : v).replace(/[&<>"]/g, function(c){
				return { '&' : '&amp;', '<' : '&lt;', '>' : '&gt;', '"' : '&quot;' }[c];
			}).replace(/'/g, '&#39;');
		}
		function liveCell(nodeId){
			try { return editor.graph.getModel().getCell(nodeId); } catch(e) { return null; }
		}
		function liveOverlayImage(color){
			var svg = '<svg xmlns="http://www.w3.org/2000/svg" width="36" height="36" viewBox="0 0 36 36">'
				+ '<circle cx="18" cy="18" r="13" fill="' + color + '" stroke="#ffffff" stroke-width="5"/></svg>';
			return new mxImage('data:image/svg+xml;base64,' + btoa(svg), 18, 18);
		}
		// 只改 view state 的描边，不写 model：不进撤销栈、不会被保存进 XML
		function paintCell(cell, color){
			var state = editor.graph.view.getState(cell);
			if(!state) return;
			state.style = mxUtils.clone(state.style);
			state.style[mxConstants.STYLE_STROKECOLOR] = color;
			state.style[mxConstants.STYLE_STROKEWIDTH] = 3;
			if(state.shape){ state.shape.apply(state); state.shape.redraw(); }
		}
		function highlightNode(nodeId, error){
			var cell = liveCell(nodeId);
			if(!cell) return;
			editor.graph.removeCellOverlays(cell);
			editor.graph.addCellOverlay(cell, new mxCellOverlay(
				liveOverlayImage(error ? '#dc2626' : '#5e6ad2'),
				error ? '执行出错' : '执行中',
				mxConstants.ALIGN_RIGHT, mxConstants.ALIGN_TOP, new mxPoint(-6, 6)));
			paintCell(cell, error ? '#dc2626' : '#5e6ad2');
		}
		function clearNodeHighlight(nodeId){
			var cell = liveCell(nodeId);
			if(!cell) return;
			editor.graph.removeCellOverlays(cell);
			editor.graph.refresh(cell);	// 按 model 样式恢复描边
		}
		function renderLivePanel(){
			var $nodes = $(".test-window-container .gf-live-nodes");
			if($nodes.length == 0) return;
			var chips = [], hasRunning = false, hasError = false;
			for(var id in liveNodes){
				var entry = liveNodes[id];
				if(entry.error){
					hasError = true;
					chips.push('<span class="gf-live-chip gf-chip-error">' + escHtml(entry.name) + ' · 出错</span>');
				}else if(entry.count > 0){
					hasRunning = true;
					chips.push('<span class="gf-live-chip">' + escHtml(entry.name) + (entry.count > 1 ? ' ×' + entry.count : '') + '</span>');
				}
			}
			if(!chips.length){
				chips.push('<span class="gf-live-empty">' + (liveFinished ? '执行完成' : '等待节点执行…') + '</span>');
			}
			$nodes.html(chips.join(''));
			var $dot = $(".test-window-container .gf-live-dot");
			$dot.attr('class', 'gf-live-dot' + (hasError ? ' gf-error' : (hasRunning ? ' gf-running' : '')));
			var $vars = $(".test-window-container .gf-live-vars");
			if(liveLast){
				var vars = liveLast.variables || {};
				var keys = Object.keys(vars);
				var html = '<span class="gf-live-empty">' + escHtml(liveLast.name) + ' ' + escHtml(liveLast.status)
					+ (keys.length ? ' · 变量：' : ' · 无变量') + '</span>';
				html += keys.map(function(k){
					var v = vars[k];
					var text = (v != null && typeof v == 'object') ? JSON.stringify(v) : String(v == null ? '' : v);
					return '<span class="gf-live-var"><code>' + escHtml(k) + '</code><span title="' + escHtml(text) + '">' + escHtml(text) + '</span></span>';
				}).join('');
				$vars.html(html);
			}else{
				$vars.html('');
			}
		}
		function onNodeEvent(eventType, message){
			message = message || {};
			var nodeId = message.nodeId;
			var name = message.nodeName || message.shape || ('节点 ' + nodeId);
			var entry = liveNodes[nodeId] || (liveNodes[nodeId] = { name : name, count : 0, error : false });
			entry.name = name;
			var status;
			if(eventType == 'nodeStart'){
				entry.count++;
				entry.error = false;
				highlightNode(nodeId, false);
				status = '执行中';
			}else if(eventType == 'nodeEnd'){
				entry.count = Math.max(0, entry.count - 1);
				if(entry.count == 0 && !entry.error){
					clearNodeHighlight(nodeId);
					delete liveNodes[nodeId];
				}
				status = '已完成';
			}else{	// nodeError
				entry.count = Math.max(0, entry.count - 1);
				entry.error = true;
				highlightNode(nodeId, true);
				status = '执行出错';
			}
			liveLast = { name : name, status : status, variables : message.variables || {} };
			renderLivePanel();
		}
		// 结束/停止：清掉运行中高亮，出错节点的红色保留
		function finishLive(){
			liveFinished = true;
			for(var id in liveNodes){
				if(!liveNodes[id].error){
					clearNodeHighlight(id);
					delete liveNodes[id];
				}else{
					liveNodes[id].count = 0;
				}
			}
			renderLivePanel();
		}
		// 重新开始/关闭窗口：全部恢复
		function resetLive(){
			for(var id in liveNodes) clearNodeHighlight(id);
			liveNodes = {};
			liveLast = null;
			liveFinished = false;
			renderLivePanel();
		}
		var testWindowIndex = layui.layer.open({
			id : 'test-window',
			content : '<div class="test-window-container"><div class="gf-live-panel"><div class="gf-live-head"><span class="gf-live-dot"></span><b>实时进度</b><span class="gf-live-nodes"><span class="gf-live-empty">等待节点执行…</span></span></div><div class="gf-live-vars"></div></div><div class="output-container"><div class="layui-tab layui-tab-fixed layui-tab-brief"><ul class="layui-tab-title"></ul><div class="layui-tab-content"></div></div></div><canvas class="log-container" width="960" height="100"></canvas></div>',
			area : ["980px","600px"],
			shade : 0,
			title : '测试窗口',
			btn : ['关闭','显示/隐藏输出','显示/隐藏日志','停止'],
			btn2 : function(){
				var $output = $(".test-window-container .output-container");
				var $log = $(".test-window-container .log-container");
				if($output.is(":hidden")){
					$output.show();
					$output.find("canvas").each(function(){
						if($log.is(":hidden")){
							this.height = 420;
						}else{
							this.height = 300;
						}
					})
					$log.attr('height',100)
					LogViewer.resize();
					for(var tableId in tableMap){
						tableMap[tableId].instance.resize();
					}
				}else{
					$output.hide();
					$log.attr('height',500);
					LogViewer.resize();
					for(var tableId in tableMap){
						tableMap[tableId].instance.resize();
					}
				}
				return false;
			},
			btn3 : function(){
				var $output = $(".test-window-container .output-container");
				var $log = $(".test-window-container .log-container");
				if($log.is(":hidden")){
					$log.show();
					$log.attr('height',$output.is(":hidden") ? 500 : 100)
					$output.find("canvas").each(function(){
						this.height = 300;
					});
					LogViewer.resize();
					for(var tableId in tableMap){
						tableMap[tableId].instance.resize();
					}
				}else{
					$log.hide();
					$output.find("canvas").each(function(){
						this.height = 420;
					});
					LogViewer.resize();
					for(var tableId in tableMap){
						tableMap[tableId].instance.resize();
					}
				}
				return false;
			},
			btn4 : function(){
				var $btn = $("#layui-layer" + testWindowIndex).find('.layui-layer-btn3');
				if($btn.html() == '停止'){
					socket.send(JSON.stringify({
						eventType : 'stop'
					}));
					finishLive();
				}else{
					resetLive();
					socket.send(JSON.stringify({
						eventType : 'test',
						message : editor.getXML()
					}));
					$btn.html('停止');
				}
				return false;
			},
			end : function(){
				resetLive();
				if(socket){
					socket.close();
				}
				if(LogViewer){
					LogViewer.destory();
				}
				for(var tableId in tableMap){
					tableMap[tableId].instance.destory();
				}
			},
			success : function(layero,index){
				var logElement = $(".test-window-container .log-container")[0];
				var colors = {
					'array' : '#2a00ff',
					'object' : '#2a00ff',
					'boolean' : '#600100',
					'number' : '#000E59'
				}
				LogViewer = new CanvasViewer({
					element : logElement,
					onClick : function(e){
						onCanvasViewerClick(e,'日志');
					}
				});
				$(layero).find(".layui-layer-btn")
					.append('<div class="layui-inline"><input type="text" class="layui-input" placeholder="输入关键字过滤日志"/></div>')
					.on("keyup","input",function(){
						LogViewer.filter(this.value);
					});
				socket = createWebSocket({
					onopen : function(){
						socket.send(JSON.stringify({
							eventType : 'test',
							message : editor.getXML()
						}));
					},
					onmessage : function(e){
						var event = JSON.parse(e.data);
						var eventType = event.eventType;
						var message = event.message;
						if(eventType == 'finish'){
							$("#layui-layer" + testWindowIndex).find('.layui-layer-btn3').html('重新开始');
							finishLive();
						}else if(eventType == 'nodeStart' || eventType == 'nodeEnd' || eventType == 'nodeError'){
							onNodeEvent(eventType, message);
						}else if(eventType == 'output'){
							var tableId = 'output-' + message.nodeId;
							var $table = $('#' + tableId);
							if($table.length == 0){
								tableMap[tableId] = {
									index : 0
								};
								var $tab = $(".test-window-container .output-container .layui-tab")
								if(first){
									$tab.find(".layui-tab-title").append('<li  class="layui-this">输出-'+tableId+'</li>');
									$tab.find(".layui-tab-content").append('<div class="layui-tab-item layui-show" data-output="'+tableId+'"></div>');
									first = false;
								}else{
									$tab.find(".layui-tab-title").append('<li>输出-'+tableId+'</li>');
									$tab.find(".layui-tab-content").append('<div class="layui-tab-item" data-output="'+tableId+'"></div>');
								}
								$table = $('<canvas width="960" height="300"/>').appendTo($(".test-window-container .output-container .layui-tab-item[data-output="+tableId+"]"));
								$table.attr('id',tableId);
								tableMap[tableId].instance = new CanvasViewer({
									element : document.getElementById(tableId),
									grid : true,
									header : true,
									style : {
										font : '12px Arial'
									},
									onClick : function(e){
										onCanvasViewerClick(e,'表格');
									}
								})
								var cols = [];
								var texts = [new CanvasText({
									text : '序号',
									maxWidth : 100
								})];
								for(var i =0,len = message.outputNames.length;i<len;i++){
									texts.push(new CanvasText({
										text : message.outputNames[i],
										maxWidth : 200,
										click : true
									}));
								}
								tableMap[tableId].instance.append(texts);
							}
							var texts = [new CanvasText({
								text : ++tableMap[tableId].index,
								maxWidth : 200,
								click : true
							})];
							for(var i =0,len = message.outputNames.length;i<len;i++){
								texts.push(new CanvasText({
									text : message.values[i],
									maxWidth : 200,
									click : true
								}));
							}
							tableMap[tableId].instance.append(texts);
							tableMap[tableId].instance.scrollTo(-1);
						}else if(eventType == 'log'){
							var texts = [];
							var defaultColor = message.level == 'error' ? 'red' : '';
							texts.push(new CanvasText({
								text : message.level,
								color : defaultColor
							}));
							texts.push(new CanvasText({
								text : event.timestamp,
								color : defaultColor
							}));
							var temp = message.message.split("{}");
							message.variables = message.variables || [];
							for(var i=0,len=temp.length;i<len;i++){
								if(temp[i]!=''){
									texts.push(new CanvasText({
										text : temp[i],
										color : defaultColor
									}))
								}
								var object = message.variables[i];
								if(object != undefined){
									var variableType = '';
									var displayText = object;
									if(Array.isArray(object)){
										variableType = 'array';
										displayText = JSON.stringify(displayText);
									}else{
										variableType = typeof object;
										if(variableType == 'object'){
											displayText = JSON.stringify(displayText);	
										}
									}
									texts.push(new CanvasText({
										text : displayText,
										maxWidth : 330,
										color : colors[variableType] || '#025900',
										click : true
									}))
								}
							}
							LogViewer.append(texts);
							LogViewer.scrollTo(-1);
						}
					}
				});
			}
		})
	}).on('click',".btn-return",function(){
		location.href="gitleeList.html"
	}).on('click','.btn-save',function(){
		Save();
	})
}
function onCanvasViewerClick(e,source){
	var msg = e.text;
	var json;
	try{
		json = JSON.parse(msg);
		if(!(Array.isArray(json) || typeof json == 'object')){
			json = null;
		}
	}catch(e){
		
	}
	if(!json){
		var temp = document.createElement("div");
		(temp.textContent != null) ? (temp.textContent = msg) : (temp.innerText = msg);
		msg = temp.innerHTML;
		temp = null;
	}
	layer.open({
	  type : 1,
	  title : source +'内容',
	  content: '<div class="message-content" style="padding:10px;'+(json ? '':'font-weight:bold;')+'">'+(json ? '' : msg.replace(/\n/g,'<br>'))+'</div>',
	  shade : 0,
	  area : json ? ['700px','500px'] : 'auto',
	  maxmin : true,
	  maxWidth : (json ? undefined : 700),
	  maxHeight : (json ? undefined : 500),
	  success : function(dom,index){
		 var $dom = $(dom).find(".message-content");
		 if(json){
			 jsonTree.create(json,$dom[0]);
		 }
	  }
	}); 
}
function createWebSocket(options){
	options = options || {};
	var socket = new WebSocket(options.url || (location.origin.replace("http",'ws') + '/ws'));
	socket.onopen = options.onopen;
	socket.onmessage = options.onmessage;
	socket.onerror = options.onerror || function(){
		layer.layer.msg('WebSocket错误');
	}
	return socket;
}

var flowId;
function Save(){
	$.ajax({
		url : 'gitlee/save',
		type : 'post',
		data : {
			id : getQueryString('id') || flowId,
			xml : editor.getXML(),
			name : editor.graph.getModel().getRoot().data.get('gitleeName') || '未定义名称',
		},
		success : function(id) {
			flowId = id;
			layui.layer.msg('保存成功', {
				time : 800
			}, function() {
				// location.href = "gitleeList.html";
			})
		}
	})
}