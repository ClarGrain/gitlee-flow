package org.gitlee.flow.core.executor.function.extension;

import java.util.Objects;

import org.gitlee.flow.annotation.Comment;
import org.gitlee.flow.annotation.Example;
import org.gitlee.flow.core.utils.ExtractUtils;
import org.gitlee.flow.executor.FunctionExtension;
import org.springframework.stereotype.Component;

import com.alibaba.fastjson2.JSON;

@Component
public class ObjectFunctionExtension implements FunctionExtension{
	
	@Override
	public Class<?> support() {
		return Object.class;
	}
	
	@Comment("将对象转为string类型")
	@Example("${objVar.string()}")
	public static String string(Object obj){
		if (obj instanceof String) {
			return (String) obj;
		}
		return Objects.toString(obj);
	}
	
	@Comment("根据jsonpath提取内容")
	@Example("${objVar.jsonpath('$.code')}")
	public static Object jsonpath(Object obj,String path){
		if(obj instanceof String){
			return ExtractUtils.getValueByJsonPath(JSON.parse((String)obj), path);
		}
		return ExtractUtils.getValueByJsonPath(obj, path);
	}

}
