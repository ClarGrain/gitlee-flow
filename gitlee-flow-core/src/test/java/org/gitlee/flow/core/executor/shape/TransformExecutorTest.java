package org.gitlee.flow.core.executor.shape;

import java.util.List;
import java.util.Objects;

/**
 * TransformExecutor 核心逻辑测试。
 * 本地 ~/.m2 无 junit/spring-test jar（离线），故不引入 test 依赖，
 * 用 main + 断言形式编写，可直接运行：
 *   java -cp gitlee-flow-core/target/test-classes:gitlee-flow-core/target/classes:... \
 *        org.gitlee.flow.core.executor.shape.TransformExecutorTest
 * 引入 spring-boot-starter-test 后可平移为 JUnit 用例（断言一一对应）。
 */
public class TransformExecutorTest {

	public static void main(String[] args) {
		trimFilterDistinct();
		sortLimitReverse();
		scalarValue();
		parseOperationsSkipsBlankAndComment();
		unknownOperationThrows();
		badLimitThrows();
		System.out.println("TransformExecutorTest: all passed");
	}

	static void trimFilterDistinct() {
		Object result = TransformExecutor.transform(
				List.of(" b ", "a", "", "  ", "b", " a "),
				List.of("trim", "filterNotBlank", "distinct"));
		assertEquals(List.of("b", "a"), result, "trim+filterNotBlank+distinct");
	}

	static void sortLimitReverse() {
		assertEquals(List.of(1, 2, 3),
				TransformExecutor.transform(List.of(3, 1, 2), List.of("sort")), "sort numbers");
		assertEquals(List.of("c", "b"),
				TransformExecutor.transform(List.of("a", "c", "b"), List.of("sortDesc", "limit:2")),
				"sortDesc+limit");
		assertEquals(List.of(3, 2, 1),
				TransformExecutor.transform(List.of(1, 2, 3), List.of("reverse")), "reverse");
		assertEquals(List.of(2, 3),
				TransformExecutor.transform(new Integer[] { 1, 2, 3 }, List.of("skip:1")), "array+skip");
		assertEquals(List.of("A", "B"),
				TransformExecutor.transform(List.of("a", "B"), List.of("upper")), "upper");
	}

	static void scalarValue() {
		assertEquals("hello", TransformExecutor.transform(" hello ", List.of("trim")), "scalar trim");
		assertEquals(null, TransformExecutor.transform("   ", List.of("trim", "filterNotBlank")),
				"scalar blank -> null");
		assertEquals(42, TransformExecutor.transform(42, List.of("distinct", "sort", "limit:1")),
				"scalar collection ops are no-op");
	}

	static void parseOperationsSkipsBlankAndComment() {
		assertEquals(List.of("trim", "distinct"),
				TransformExecutor.parseOperations(" trim \n\n# comment\ndistinct\n"), "parseOperations");
		assertEquals(List.of(), TransformExecutor.parseOperations(null), "parseOperations null");
	}

	static void unknownOperationThrows() {
		assertThrows(() -> TransformExecutor.transform(List.of(1), List.of("nope")), "unknown op");
	}

	static void badLimitThrows() {
		assertThrows(() -> TransformExecutor.transform(List.of(1), List.of("limit")), "limit no arg");
		assertThrows(() -> TransformExecutor.transform(List.of(1), List.of("limit:x")), "limit not int");
		assertThrows(() -> TransformExecutor.transform(List.of(1), List.of("limit:-1")), "limit negative");
	}

	static void assertEquals(Object expected, Object actual, String label) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError(label + ": expected <" + expected + "> but was <" + actual + ">");
		}
	}

	static void assertThrows(Runnable runnable, String label) {
		try {
			runnable.run();
		} catch (IllegalArgumentException expected) {
			return;
		}
		throw new AssertionError(label + ": expected IllegalArgumentException");
	}
}
