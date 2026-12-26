# 插件开发指南

gitlee-flow 支持通过 Java SPI（`java.util.ServiceLoader`）加载外部插件，无需修改
平台源码即可扩展表达式函数、变量方法与流程节点。插件 jar 放到应用 classpath
后重启即可生效，加载结果可在 `GET /gitlee/plugins` 查看。

## 三类扩展点

| 扩展点 | 接口 | 用途 | 表达式/流程中的用法 |
| --- | --- | --- | --- |
| 自定义函数 | `org.gitlee.flow.executor.FunctionExecutor` | 新增一组带前缀的表达式函数 | `${前缀.方法(参数)}` |
| 变量方法扩展 | `org.gitlee.flow.executor.FunctionExtension` | 给某类变量新增链式方法 | `${变量.方法(参数)}` |
| 自定义节点 | `org.gitlee.flow.executor.ShapeExecutor` | 新增一种流程节点（shape） | 编辑器中拖拽使用，引擎按 shape 分发执行 |

三个接口都定义在 `gitlee-flow-api` 模块中，插件工程只需依赖该模块
（Java 17）。

## 接口说明

### FunctionExecutor（自定义函数）

```java
package org.gitlee.flow.executor;

public interface FunctionExecutor {
    /** 函数前缀，表达式中以 ${前缀.方法(...)} 调用 */
    String getFunctionPrefix();
}
```

函数本体是实现类中的 `public static` 方法，方法名即函数名。建议给每个方法
加 `@Comment`（说明）与 `@Example`（示例）注解，站内「函数库」页会据此展示
文档。内置前缀有 `base64`、`date`、`extract`、`file`、`json`、`list`、
`random`、`string`、`url`，自定义前缀不要与之重复。

### FunctionExtension（变量方法扩展）

```java
package org.gitlee.flow.executor;

public interface FunctionExtension {
    /** 支持的变量类型，如 String.class、List.class */
    Class<?> support();
}
```

扩展方法同样是 `public static` 方法，**第一个参数是变量本身**，其余参数为
表达式中传入的参数。例如 `support()` 返回 `String.class`、方法签名为
`public static String mask(String source, int keep)`，表达式中即可写
`${strVar.mask(4)}`。内置已扩展的类型有 `String`、`List`、`Object[]`、
`Date`、jsoup 的 `Element`/`Elements` 与 `GitleeResponse`。

### ShapeExecutor（自定义节点）

```java
package org.gitlee.flow.executor;

public interface ShapeExecutor {
    /** 节点形状名（唯一标识），不能与内置 shape 冲突 */
    String supportShape();

    /**
     * 节点执行逻辑
     * @param node      当前节点，配置项通过 node.getStringJsonValue(key) 读取
     * @param context   执行上下文，可用 context.info/debug/error 写运行日志
     * @param variables 流程全部变量，结果写回此 Map 供后续节点使用
     */
    void execute(GitleeNode node, GitleeContext context, Map<String, Object> variables);

    /** 节点在编辑器中的展示信息（名称/标题），可不实现 */
    default Shape shape() { return null; }

    /** 是否允许在线程池中并行执行，默认 true；有共享状态时返回 false */
    default boolean isThread() { return true; }
}
```

内置 shape 有：`start`、`request`、`jsonApi`、`variable`、`transform`、
`output`、`executeSql`、`function`、`process`、`export`、`webhook`、
`render`、`dedup`。自定义 `supportShape()` 不能与这些名称冲突。

## 示例：自定义函数

一个给手机号脱敏的函数插件，表达式中写 `${myfn.maskPhone(phone)}`：

```java
package com.example.gitlee.plugin;

import org.gitlee.flow.annotation.Comment;
import org.gitlee.flow.annotation.Example;
import org.gitlee.flow.executor.FunctionExecutor;

public class MyFunctionExecutor implements FunctionExecutor {

    @Override
    public String getFunctionPrefix() {
        return "myfn";
    }

    @Comment("手机号脱敏，保留前 3 位与后 4 位")
    @Example("${myfn.maskPhone(phone)}")
    public static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
```

变量方法扩展同理：实现 `FunctionExtension`，`support()` 返回目标类型，
静态方法首参为变量本身。

## 示例：自定义节点

一个把变量值转大写并写回的节点，配置项为 `upper-source`（源变量名）与
`upper-target`（目标变量名）：

```java
package com.example.gitlee.plugin;

import java.util.Map;

import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.Shape;

public class UpperCaseExecutor implements ShapeExecutor {

    @Override
    public String supportShape() {
        return "upperCase"; // 不能与内置 shape 冲突
    }

    @Override
    public Shape shape() {
        Shape shape = new Shape();
        shape.setName("upperCase");
        shape.setTitle("转大写");
        shape.setLabel("转大写");
        return shape;
    }

    @Override
    public void execute(GitleeNode node, GitleeContext context,
                        Map<String, Object> variables) {
        String source = node.getStringJsonValue("upper-source");
        String target = node.getStringJsonValue("upper-target");
        Object value = variables.get(source);
        String result = value == null ? null : value.toString().toUpperCase();
        variables.put(target, result);
        context.debug("转大写 {} -> {}: {}", source, target, result);
    }
}
```

## 注册与打包

插件通过 `META-INF/services` 注册。在插件工程的
`src/main/resources/META-INF/services/` 下按接口全限定名建文件，文件内容为
实现类的全限定名（一行一个，可注册多个）：

```
META-INF/services/org.gitlee.flow.executor.FunctionExecutor
    → com.example.gitlee.plugin.MyFunctionExecutor
META-INF/services/org.gitlee.flow.executor.FunctionExtension
    → com.example.gitlee.plugin.MyStringExtension
META-INF/services/org.gitlee.flow.executor.ShapeExecutor
    → com.example.gitlee.plugin.UpperCaseExecutor
```

打包与部署：

1. 插件工程依赖 `gitlee-flow-api`（版本与平台一致），`mvn package` 打成 jar；
2. 把插件 jar 放到应用 classpath（例如与应用 jar 同目录并以
   `java -cp gitlee-flow.jar:my-plugin.jar ...` 启动，或放入部署环境约定的
   classpath 目录）；
3. 重启应用，启动时通过 `ServiceLoader` 扫描并加载三类扩展；
4. 访问 `GET /gitlee/plugins` 确认插件已被加载（函数前缀、扩展类型、
   节点 shape 应出现在返回结果中），再到编辑器/表达式中实际调用验证。

## 加载优先级

同一扩展点出现多个实现时，**Spring bean 优先**：平台内置实现都是 Spring
`@Component`，插件经 `ServiceLoader` 加载的实现不会覆盖同前缀
（FunctionExecutor）、同支持类型（FunctionExtension）或同 shape
（ShapeExecutor）的 Spring bean。想替换内置行为需改平台源码注册为 bean，
插件方式只适合新增。

## 注意事项

- **无参构造**：`ServiceLoader` 通过反射实例化，实现类必须是 `public` 且有
  `public` 无参构造（默认构造即可），不要只提供带参构造。
- **shape 不能与内置冲突**：`supportShape()` 与内置 shape 重名时不会覆盖
  内置节点（见上文内置清单），请用带业务前缀的独特名称，如 `myUpperCase`。
- **函数前缀与扩展类型同理**：与内置前缀/类型重复的插件实现不会生效，
  先到 `GET /gitlee/plugins` 核对实际加载结果。
- **没有 Spring 注入**：`ServiceLoader` 实例化的插件不在 Spring 容器中，
  `@Autowired` 不会生效；依赖请在构造/静态初始化中自行创建，或只用静态方法。
- **线程安全**：节点执行器可能被线程池并行调用（`isThread()` 默认 `true`），
  实现类不要保存可变共享状态；确有共享状态时让 `isThread()` 返回 `false`。
- **异常处理**：`execute` 中抛出的异常会让当前节点执行失败并记入运行记录，
  可预期的业务问题建议用 `context.error(...)` 记录后降级处理。
- **版本兼容**：插件按 Java 17 编译，`gitlee-flow-api` 版本与部署的平台
  版本保持一致；升级平台后建议重新编译插件并复查 `/gitlee/plugins`。
