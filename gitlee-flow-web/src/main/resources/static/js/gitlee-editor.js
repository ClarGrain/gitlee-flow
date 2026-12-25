function JsonProperty(object){
	this.object = object || {};
}
JsonProperty.prototype.reset = function(object){
	return this.object = object;
}
JsonProperty.prototype.set = function(key,value){
	return this.object[key] = value;
}
JsonProperty.prototype.get = function(key){
	return this.object[key]
}
function GitleeEditor(options){
	options = options || {};
	var emptyFunction = function(){}
	this.selectedCellListener = options.selectedCellListener || emptyFunction;
	if(mxClient.isBrowserSupported()){
		this.editor = new mxEditor();
		this.editor.setGraphContainer(options.element);
		this.graph = this.editor.graph;
		this.graph.setConnectable(true);
		this.graph.setMultigraph(false);	//禁止重复连接
		this.graph.setAllowLoops(true);		//允许自己连自己
		this.graph.isHtmlLabel = function(cell){
			return !this.isSwimlane(cell);
		}
		mxConstants.MIN_HOTSPOT_SIZE = 16;
		mxGraphHandler.prototype.guidesEnabled = true
		//注册json编码器
		this.registerJsonCodec();
		//配置样式
		this.configureStylesheet();
		this.keyHandler = new mxKeyHandler(this.graph);
		this.keyHandler.getFunction = function(evt) {
			if (evt != null)
			{
				return (mxEvent.isControlDown(evt) || (mxClient.IS_MAC && evt.metaKey)) ? this.controlKeys[evt.keyCode] : this.normalKeys[evt.keyCode];
			}
			return null;
		}
		this.bindKeyAction();
		var _this = this;
		//选择节点事件
		this.graph.getSelectionModel().addListener(mxEvent.CHANGE,function(sender,evt){
			_this.onSelectedCell(sender,evt);
		});
	}
}
GitleeEditor.prototype.bindKeyAction = function(){
	var _this = this;
	this.keyHandler.bindKey(46,function(){	//按Delete
		_this.deleteSelectCells();
	});
	this.keyHandler.bindControlKey(90,function(){	//Ctrl+Z
		_this.execute('undo');
	})
	this.keyHandler.bindControlKey(89,function(){	//Ctrl+Y
		_this.execute('redo');
	})
	this.keyHandler.bindControlKey(88,function(){ // Ctrl+X
		_this.execute('cut');
	});
	this.keyHandler.bindControlKey(67, function(){	// Ctrl+C
		_this.execute('copy');
	});
	this.keyHandler.bindControlKey(86,function(){	// Ctrl+V
		_this.execute('paste');
	});
	/*keyHandler.bindControlKey(83,function(){	// Ctrl+S
		Save();
	});
	keyHandler.bindControlKey(81,function(){	// Ctrl+S
		$(".btn-test").click();
	});*/
	this.keyHandler.bindControlKey(65,function(){	// Ctrl+A
		editor.execute('selectAll');
	});
}
GitleeEditor.prototype.configureStylesheet = function(){
	var style = new Object();
	style = this.graph.getStylesheet().getDefaultEdgeStyle();
	//style[mxConstants.STYLE_EDGE] = mxEdgeStyle.OrthConnector;
	style[mxConstants.STYLE_STROKECOLOR] = '#b6b6bf';
	style[mxConstants.STYLE_STROKEWIDTH] = '1.6';
	style[mxConstants.STYLE_ROUNDED] = '1';
	style = this.graph.getStylesheet().getDefaultVertexStyle();
	style[mxConstants.STYLE_STROKECOLOR] = '#d4d4d8';
	style[mxConstants.STYLE_FONTSIZE] = 12;
	style[mxConstants.STYLE_FONTFAMILY] = '-apple-system,"PingFang SC","Microsoft YaHei",sans-serif';
	style[mxConstants.STYLE_FONTCOLOR] = '#3f3f46';
	this.graph.alternateEdgeStyle = 'elbow=vertical';
}
GitleeEditor.prototype.deleteSelectCells = function(){
	this.graph.escape();
	var selectCells = this.graph.getDeletableCells(this.graph.getSelectionCells());
	if (selectCells != null && selectCells.length > 0){
		var cells = [];
		for(var i =0,len = selectCells.length;i<len;i++){
			var cell = selectCells[i];
			if((!cell.isVertex())||(cell.data&&cell.data.get('shape') != 'start')){
				cells.push(cell);
			}
		}
		if(cells.length == 0){
			return;
		}
		var parents = (this.graph.selectParentAfterDelete) ? this.graph.model.getParents(cells) : null;
		this.graph.removeCells(cells, true);
		if (parents != null){
			var select = [];
			for (var i = 0; i < parents.length; i++){
				if (this.graph.model.contains(parents[i]) &&
					(this.graph.model.isVertex(parents[i]) ||
					this.graph.model.isEdge(parents[i]))){
					select.push(parents[i]);
				}
			}
			this.graph.setSelectionCells(select);
		}
	}
}
GitleeEditor.prototype.addShape = function(shape,label,element,defaultAdd){
	var style = new Object();
	style[mxConstants.STYLE_SHAPE] = mxConstants.SHAPE_IMAGE;
	style[mxConstants.STYLE_VERTICAL_ALIGN] = mxConstants.ALIGN_TOP;
	style[mxConstants.STYLE_IMAGE_WIDTH] = 42;
	style[mxConstants.STYLE_IMAGE_HEIGHT] = 42;
	style[mxConstants.STYLE_IMAGE] = element.src;
	style[mxConstants.STYLE_PERIMETER] = mxPerimeter.RectanglePerimeter;
	style[mxConstants.STYLE_FONTCOLOR] = '#3f3f46';
	style[mxConstants.STYLE_FONTSIZE] = 12;
	style[mxConstants.STYLE_FONTFAMILY] = '-apple-system,"PingFang SC","Microsoft YaHei",sans-serif';
	style[mxConstants.STYLE_SPACING_TOP] = -34;
	this.graph.getStylesheet().putCellStyle(shape,style);
	var _this = this;
	var funct = function(graph, evt, cell, x, y){
		var parent = _this.graph.getDefaultParent();
		var model = _this.graph.getModel();
		model.beginUpdate();
		var cell;
		try{
			cell = _this.graph.insertVertex(parent, null, label, x, y, 42, 42,shape);
			cell.data = new JsonProperty();
			cell.data.set('shape',shape);
		}finally{
			model.endUpdate();
		}
		_this.graph.setSelectionCell(cell);
	}
	var dragElt = document.createElement('div');
	dragElt.style.border = 'dashed #5e6ad2 1.5px';dragElt.style.borderRadius = '10px';dragElt.style.background = 'rgba(94,106,210,.07)';
	dragElt.style.width = '42px';
	dragElt.style.height = '42px';
	var ds = mxUtils.makeDraggable(element, this.graph, funct, dragElt, 0, 0, true, true);
	ds.setGuidesEnabled(true);
	if(defaultAdd){
		var parent = this.graph.getDefaultParent();
		var model = this.graph.getModel();
		model.beginUpdate();
		try{
			cell = this.graph.insertVertex(parent, null, label, 80, 80, 32, 32,shape);
			cell.data = new JsonProperty();
			cell.data.set('shape',shape);
		}finally{
			model.endUpdate();
		}
	}
}
GitleeEditor.prototype.registerJsonCodec = function(){
	var codec = new mxObjectCodec(new JsonProperty());
	codec.encode = function(enc,obj){
		var node = enc.document.createElement('JsonProperty');
		mxUtils.setTextContent(node, JSON.stringify(obj.object));
		return node;
	}
	codec.decode = function(dec, node, into){
		return new JsonProperty(JSON.parse(mxUtils.getTextContent(node)));
	}
	mxCodecRegistry.register(codec);
}
GitleeEditor.prototype.onSelectedCell = function(sender,evt){
	this.selectedCellListener(this.getSelectedCell());
}
GitleeEditor.prototype.getModel = function(){
	return this.graph.getModel();
}
GitleeEditor.prototype.execute = function(action){
	this.editor.execute(action);
}
GitleeEditor.prototype.getSelectedCell = function(){
	var cell = this.graph.getSelectionCell() || this.graph.getModel().getRoot();
	cell.data = cell.data || new JsonProperty();
	return cell;
}
GitleeEditor.prototype.getXML = function(){
	return mxUtils.getPrettyXml(new mxCodec(mxUtils.createXmlDocument()).encode(this.graph.getModel()));
}
GitleeEditor.prototype.setXML = function(xml){
	var doc = mxUtils.parseXml(xml);
	var root = doc.documentElement;
	var dec = new mxCodec(root.ownerDocument);
	dec.decode(root,this.getModel());
	this.normalizeNodeSize();
}
GitleeEditor.prototype.normalizeNodeSize = function(){
	// 旧流程节点是 24px，统一放大到 42px 与新图标匹配（仅显示，保存时写入新尺寸）
	var model = this.getModel();
	var cells = this.graph.getChildVertices(this.graph.getDefaultParent());
	model.beginUpdate();
	try{
		for(var i = 0;i < cells.length;i++){
			var geo = model.getGeometry(cells[i]);
			if(geo && geo.width < 42){
				geo = geo.clone();
				geo.x -= (42 - geo.width) / 2;
				geo.y -= (42 - geo.height) / 2;
				geo.width = 42; geo.height = 42;
				model.setGeometry(cells[i], geo);
			}
		}
	}finally{ model.endUpdate(); }
}
GitleeEditor.prototype.importFromUrl = function(url){
	var req = mxUtils.load(url);
	var root = req.getDocumentElement();
	var dec = new mxCodec(root.ownerDocument);
	dec.decode(root, this.getModel());
	this.normalizeNodeSize();
}