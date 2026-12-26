package org.gitlee.flow.core.service;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.gitlee.flow.context.GitleeContext;
import org.gitlee.flow.core.Gitlee;
import org.gitlee.flow.core.config.SchemaInitializer;
import org.gitlee.flow.core.executor.function.Base64FunctionExecutor;
import org.gitlee.flow.core.executor.function.DateFunctionExecutor;
import org.gitlee.flow.core.executor.function.ExtractFunctionExecutor;
import org.gitlee.flow.core.executor.function.FileFunctionExecutor;
import org.gitlee.flow.core.executor.function.JsonFunctionExecutor;
import org.gitlee.flow.core.executor.function.ListFunctionExecutor;
import org.gitlee.flow.core.executor.function.RandomFunctionExecutor;
import org.gitlee.flow.core.executor.function.StringFunctionExecutor;
import org.gitlee.flow.core.executor.function.UrlFunctionExecutor;
import org.gitlee.flow.core.executor.function.extension.ArrayFunctionExtension;
import org.gitlee.flow.core.executor.function.extension.DateFunctionExtension;
import org.gitlee.flow.core.executor.function.extension.ElementFunctionExtension;
import org.gitlee.flow.core.executor.function.extension.ElementsFunctionExtension;
import org.gitlee.flow.core.executor.function.extension.ListFunctionExtension;
import org.gitlee.flow.core.executor.function.extension.ObjectFunctionExtension;
import org.gitlee.flow.core.executor.function.extension.ResponseFunctionExtension;
import org.gitlee.flow.core.executor.function.extension.StringFunctionExtension;
import org.gitlee.flow.core.executor.shape.DedupExecutor;
import org.gitlee.flow.core.executor.shape.OutputExecutor;
import org.gitlee.flow.core.executor.shape.StartExecutor;
import org.gitlee.flow.core.executor.shape.VariableExecutor;
import org.gitlee.flow.core.expression.DefaultExpressionEngine;
import org.gitlee.flow.core.model.ExecutionCheckpoint;
import org.gitlee.flow.core.model.ExecutionOutput;
import org.gitlee.flow.core.model.GitleeFlow;
import org.gitlee.flow.core.repository.ExecutionCheckpointRepository;
import org.gitlee.flow.core.repository.ExecutionOutputRepository;
import org.gitlee.flow.executor.FunctionExecutor;
import org.gitlee.flow.executor.FunctionExtension;
import org.gitlee.flow.executor.ShapeExecutor;
import org.gitlee.flow.model.GitleeNode;
import org.gitlee.flow.model.GitleeOutput;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import jakarta.persistence.EntityManagerFactory;

/**
 * DB 集成验证四场景（main + 断言，无 JUnit/H2 编译依赖；H2 仅运行时 classpath 注入，
 * 因此离线 mvn testCompile 不需要新增依赖）：
 *   1. 杀进程续爬：子进程真实 kill -9（destroyForcibly=SIGKILL）+ 失败 checkpoint 续爬
 *      （restart / from_failure 两种 mode），真实 Gitlee.run/resumeCheckpoint +
 *      DedupService + ExecutionOutputService + CheckpointService 落库路径；
 *   2. 并发 resume + fencing：多线程 CAS 抢租约、旧 token 写 checkpoint 被拒；
 *   3. 增量导出并发写入：快照窗口 [since,until) + 水位边界；
 *   4. 键集游标翻页：1000 条同秒时间戳、翻页期间并发写入；
 *   附：四字节 emoji 存取、Asia/Shanghai 时区边界、datetime 秒精度差异。
 *
 * 数据库：H2 文件库 MySQL 兼容模式（MODE=MySQL）。沙箱 loopback TCP 不可用，
 * H2 AUTO_SERVER/TCP 多进程共享走不通，场景1 改为父进程关库、子进程独占文件库、
 * kill 后父进程重开（库文件存活、应用进程被杀，与 MySQL 独立服务的差异见报告）。真实 service/repository/JPQL
 * 经 Spring Data + Hibernate 执行，建表走真实 SchemaInitializer。
 * 唯一测试脚手架是 dbverify-pace 节点（限速/故障注入，模拟慢速抓取节点），
 * 不参与任何持久化逻辑。
 *
 * 复跑（仓库根目录，离线）：
 *   mvn -o -Dmaven.repo.local=$HOME/.m2/repository resources:resources compiler:compile \
 *       resources:testResources compiler:testCompile jar:jar
 *   CP=gitlee-flow-core/target/test-classes:gitlee-flow-core/target/classes:gitlee-flow-api/target/classes
 *   CP=$CP:$HOME/.cache/gf-jdk/h2.jar
 *   CP=$CP:$HOME/.m2/repository/org/antlr/antlr4-runtime/4.13.2/antlr4-runtime-4.13.2.jar
 *   CP=$CP:$(cat $HOME/.cache/gf-jdk/cp.txt)
 *   java -Dfile.encoding=UTF-8 -cp "$CP" org.gitlee.flow.core.service.DbIntegrationVerifyTest
 * 可选：-Ddbverify.only=1,2,3,4,5 只跑部分场景（5=emoji/时区）；-Ddbverify.dir=<dir> 指定 H2 文件目录。
 * 退出码：全部断言通过=0，任一失败=1。全部走生产默认（dedup 异步 isThread=true、
 * 默认有界队列、SchemaInitializer 原始 DDL），无绕缺陷的 harness hack。
 */
public class DbIntegrationVerifyTest {

    static long FIRST_STATUS_COLUMN_LENGTH = -1;
    static int passed;
    static int failed;
    static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        if (args.length > 0 && "child-run".equals(args[0])) {
            childRun(args[1], args[2], args[3]);
            return;
        }
        String only = System.getProperty("dbverify.only", "1,2,3,4,5");
        Path dir = Path.of(System.getProperty("dbverify.dir",
                System.getProperty("java.io.tmpdir") + "/gitlee-dbverify"));
        Files.createDirectories(dir);
        System.out.println("DbIntegrationVerifyTest dir=" + dir + " only=" + only
                + " tz=" + TimeZone.getDefault().getID());
        if (only.contains("1")) scenario1KillAndResume(dir);
        if (only.contains("2")) scenario2Fencing(dir);
        if (only.contains("3")) scenario3Incremental(dir);
        if (only.contains("4")) scenario4CursorPaging(dir);
        if (only.contains("5")) scenario5EmojiTimezone(dir);
        System.out.println("==== SUMMARY passed=" + passed + " failed=" + failed);
        failures.forEach(f -> System.out.println("FAILED: " + f));
        System.exit(failed == 0 ? 0 : 1);
    }

    /* ================= 断言 ================= */

    static void check(String label, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + label + " | " + detail);
        } else {
            failed++;
            failures.add(label + " | " + detail);
            System.out.println("[FAIL] " + label + " | " + detail);
        }
    }

    static void eq(String label, Object expected, Object actual) {
        check(label, Objects.equals(expected, actual), "expected=" + expected + " actual=" + actual);
    }

    /* ================= Spring 装配（真实 bean，手动组装避免拉起 Web/Quartz） ================= */

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackages = "org.gitlee.flow.core.repository",
            entityManagerFactoryRef = "emf", transactionManagerRef = "txManager")
    static class Cfg {
        static String url;

        @Bean
        static PropertySourcesPlaceholderConfigurer placeholders() {
            return new PropertySourcesPlaceholderConfigurer();
        }

        @Bean
        DataSource dataSource() {
            // 连接池（生产为 Druid 池；此处 Hikari 在离线 classpath 内）
            HikariConfig cfg = new HikariConfig();
            cfg.setDriverClassName("org.h2.Driver");
            cfg.setJdbcUrl(url);
            cfg.setUsername("sa");
            cfg.setPassword("");
            cfg.setMaximumPoolSize(10);
            cfg.setMinimumIdle(2);
            return new HikariDataSource(cfg);
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource ds) {
            return new JdbcTemplate(ds);
        }

        @Bean
        LocalContainerEntityManagerFactoryBean emf(DataSource ds) {
            LocalContainerEntityManagerFactoryBean bean = new LocalContainerEntityManagerFactoryBean();
            bean.setDataSource(ds);
            bean.setPackagesToScan("org.gitlee.flow.core.model");
            bean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            Map<String, Object> props = new HashMap<>();
            props.put("hibernate.hbm2ddl.auto", "none");
            props.put("hibernate.show_sql", "false");
            // 与生产一致：不设 hibernate.jdbc.time_zone，靠 JVM 时区 + JDBC serverTimezone
            bean.setJpaPropertyMap(props);
            return bean;
        }

        @Bean
        PlatformTransactionManager txManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        @Bean
        CheckpointService checkpointService(ExecutionCheckpointRepository repo) {
            return new CheckpointService(repo);
        }

        @Bean
        ExecutionOutputService executionOutputService(ExecutionOutputRepository repo) {
            return new ExecutionOutputService(repo);
        }

        @Bean
        DedupService dedupService(JdbcTemplate jdbc) {
            return new DedupService(jdbc);
        }

        @Bean
        ExecutionRecordService executionRecordService(
                org.gitlee.flow.core.repository.ExecutionRecordRepository repo) {
            return new ExecutionRecordService(repo);
        }

        @Bean
        SchemaInitializer schemaInitializer(JdbcTemplate jdbc) {
            return new SchemaInitializer(jdbc);
        }
    }

    static class Env implements AutoCloseable {
        final AnnotationConfigApplicationContext ctx;
        final JdbcTemplate jdbc;
        final CheckpointService checkpointService;
        final ExecutionOutputService outputService;
        final DedupService dedupService;
        final ExecutionCheckpointRepository checkpointRepo;
        final ExecutionOutputRepository outputRepo;
        final Gitlee gitlee;
        /** SchemaInitializer 建的 sp_execution_record.status 列长（生产 DDL 原始值） */
        final long statusColumnLength;
        /** 锚连接：保持 H2 文件库在本进程打开状态 */
        final java.sql.Connection anchor;

        Env(Path dir, String name) throws Exception {
            this(dir, name, false);
        }

        Env(Path dir, String name, boolean keepExisting) throws Exception {
            if (!keepExisting) {
                for (String suffix : List.of(".mv.db", ".trace.db", ".lock.db")) {
                    Files.deleteIfExists(dir.resolve(name + suffix));
                }
            }
            Cfg.url = "jdbc:h2:file:" + dir.resolve(name).toAbsolutePath()
                    // WRITE_DELAY=0: 提交即同步落盘，贴近 InnoDB 默认
                    // innodb_flush_log_at_trx_commit=1（H2 默认异步刷盘，
                    // 实测 kill -9 后 431 个已提交去重标记只剩 55 个）
                    + ";MODE=MySQL;LOCK_TIMEOUT=15000;WRITE_DELAY=0";
            ctx = new AnnotationConfigApplicationContext(Cfg.class);
            anchor = ctx.getBean(DataSource.class).getConnection();
            jdbc = ctx.getBean(JdbcTemplate.class);
            ctx.getBean(SchemaInitializer.class).run(null);
            // DDL 探针：status 列须装得下 PARTIALLY_SUCCEEDED(19)，生产 DDL 为
            // varchar(32) 且 SchemaInitializer 对存量库自动补宽；此处只记录不断言外加宽。
            Long len = jdbc.queryForObject(
                    "select character_maximum_length from information_schema.columns "
                            + "where table_name='SP_EXECUTION_RECORD' and column_name='STATUS'",
                    Long.class);
            // 首个 Env 记录列长（后续 Env 同值）
            if (FIRST_STATUS_COLUMN_LENGTH < 0) {
                FIRST_STATUS_COLUMN_LENGTH = len == null ? -1 : len;
            }
            statusColumnLength = FIRST_STATUS_COLUMN_LENGTH;
            checkpointService = ctx.getBean(CheckpointService.class);
            outputService = ctx.getBean(ExecutionOutputService.class);
            dedupService = ctx.getBean(DedupService.class);
            checkpointRepo = ctx.getBean(ExecutionCheckpointRepository.class);
            outputRepo = ctx.getBean(ExecutionOutputRepository.class);
            ExecutionRecordService recordService = ctx.getBean(ExecutionRecordService.class);
            setField(recordService, "recordEnabled", true);
            setField(recordService, "recordTest", true);
            setField(outputService, "persistMaxRows", 10000);
            gitlee = buildGitlee(recordService);
        }

        String url() {
            return Cfg.url;
        }

        private Gitlee buildGitlee(ExecutionRecordService recordService) throws Exception {
            DefaultExpressionEngine engine = new DefaultExpressionEngine();
            List<FunctionExecutor> functions = List.of(
                    new Base64FunctionExecutor(), new DateFunctionExecutor(),
                    new ExtractFunctionExecutor(), new FileFunctionExecutor(),
                    new JsonFunctionExecutor(), new ListFunctionExecutor(),
                    new RandomFunctionExecutor(), new StringFunctionExecutor(),
                    new UrlFunctionExecutor());
            List<FunctionExtension> extensions = List.of(
                    new ArrayFunctionExtension(), new DateFunctionExtension(),
                    new ElementFunctionExtension(), new ElementsFunctionExtension(),
                    new ListFunctionExtension(), new ObjectFunctionExtension(),
                    new ResponseFunctionExtension(), new StringFunctionExtension());
            setField(engine, "functionExecutors", functions);
            setField(engine, "functionExtensions", extensions);
            invokePrivate(engine, "init");

            VariableExecutor variable = new VariableExecutor();
            setField(variable, "engine", engine);
            OutputExecutor output = new OutputExecutor();
            setField(output, "engine", engine);
            // 生产默认：dedup 节点 isThread=true 异步入池，不做同步注册绕行
            DedupExecutor dedup = new DedupExecutor(engine, dedupService);
            List<ShapeExecutor> executors = List.of(new StartExecutor(), new PaceExecutor(),
                    variable, dedup, output);

            Gitlee g = new Gitlee();
            setField(g, "executors", executors);
            setField(g, "engine", engine);
            setField(g, "executionRecordService", recordService);
            setField(g, "checkpointService", checkpointService);
            setField(g, "executionOutputService", outputService);
            setField(g, "dedupService", dedupService);
            setField(g, "debugMaxConcurrent", 4);
            setField(g, "debugTimeoutMs", 120000L);
            setField(g, "failureRateThreshold", 0.5);
            setField(g, "failureRateMinSamples", 20);
            setField(g, "maxThreads", 32);
            // queueCapacity 用生产默认 0（线程数*8 有界队列+背压），不调大绕行
            invokePrivate(g, "init");
            return g;
        }

        long count(String sql, Object... args) {
            Long n = jdbc.queryForObject(sql, Long.class, args);
            return n == null ? 0 : n;
        }

        @Override
        public void close() {
            try {
                anchor.close();
            } catch (Exception ignored) {
            }
            ctx.close();
        }
    }

    static void setField(Object target, String name, Object value) throws Exception {
        // bean 可能是事务代理子类，沿类层次找字段
        Class<?> type = target.getClass();
        Field f = null;
        while (type != null && f == null) {
            try {
                f = type.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            }
        }
        if (f == null) throw new NoSuchFieldException(name + " on " + target.getClass());
        f.setAccessible(true);
        f.set(target, value);
    }

    static void invokePrivate(Object target, String name) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        m.invoke(target);
    }

    /** 测试脚手架节点：限速（模拟慢抓取）/ 故障注入（模拟目标站持续失败）。不做任何持久化。 */
    static class PaceExecutor implements ShapeExecutor {
        static volatile long sleepMs;
        static volatile int failFrom = -1;
        /** 已执行迭代计数：子进程进度自报（去重标记延迟落库，kill 前库内恒为 0） */
        static final java.util.concurrent.atomic.AtomicInteger progress =
                new java.util.concurrent.atomic.AtomicInteger();

        public String supportShape() {
            return "dbverify-pace";
        }

        public boolean isThread() {
            return false;
        }

        public void execute(GitleeNode node, GitleeContext context, Map<String, Object> variables) {
            progress.incrementAndGet();
            int i = ((Number) variables.getOrDefault("i", 0)).intValue();
            if (failFrom >= 0 && i >= failFrom) {
                throw new IllegalStateException("dbverify injected failure at i=" + i);
            }
            if (sleepMs > 0) {
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    /* ================= 流程 XML ================= */

    /**
     * start -> pace(loopCount=1000, i) -> variable(itemKey=item-${i})
     *       -> dedup(scope, strategy) --[dedupNewCount==1]--> output(item=${itemKey})
     * threadCount=1 使 dedup 异步队列有界背压，进度可观测。
     */
    static String flowXml(String scope, String strategy) {
        return "<mxGraphModel><root>"
                + "<mxCell id=\"0\"><JsonProperty as=\"data\">"
                + "{&quot;flowName&quot;:&quot;dbverify&quot;,&quot;threadCount&quot;:&quot;1&quot;,"
                + "&quot;failure-rate-threshold&quot;:&quot;0.001&quot;,"
                + "&quot;failure-rate-min-samples&quot;:&quot;20&quot;}</JsonProperty></mxCell>"
                + "<mxCell id=\"1\" parent=\"0\"/>"
                + cell("2", "start", "{&quot;shape&quot;:&quot;start&quot;}")
                + cell("3", "pace", "{&quot;shape&quot;:&quot;dbverify-pace&quot;,"
                        + "&quot;loopCount&quot;:&quot;1000&quot;,&quot;loopVariableName&quot;:&quot;i&quot;}")
                + cell("4", "var", "{&quot;shape&quot;:&quot;variable&quot;,"
                        + "&quot;variable-name&quot;:[&quot;itemKey&quot;],"
                        + "&quot;variable-value&quot;:[&quot;item-${i}&quot;]}")
                + cell("5", "dedup", "{&quot;shape&quot;:&quot;dedup&quot;,"
                        + "&quot;dedup-source&quot;:&quot;${itemKey}&quot;,"
                        + "&quot;dedup-scope&quot;:&quot;" + scope + "&quot;,"
                        + "&quot;dedup-strategy&quot;:&quot;" + strategy + "&quot;,"
                        + "&quot;dedup-target&quot;:&quot;kept&quot;}")
                + cell("6", "output", "{&quot;shape&quot;:&quot;output&quot;,"
                        + "&quot;output-name&quot;:[&quot;item&quot;],"
                        + "&quot;output-value&quot;:[&quot;${itemKey}&quot;]}")
                + edge("102", "2", "3", "")
                + edge("103", "3", "4", "")
                + edge("104", "4", "5", "")
                + edge("105", "5", "6", "${dedupNewCount == 1}")
                + "</root></mxGraphModel>";
    }

    static String cell(String id, String name, String json) {
        return "<mxCell id=\"" + id + "\" value=\"" + name + "\" parent=\"1\" vertex=\"1\">"
                + "<JsonProperty as=\"data\">" + json + "</JsonProperty></mxCell>";
    }

    static String edge(String id, String source, String target, String condition) {
        return "<mxCell id=\"" + id + "\" parent=\"1\" edge=\"1\" source=\"" + source
                + "\" target=\"" + target + "\"><JsonProperty as=\"data\">"
                + "{&quot;value&quot;:&quot;&quot;,&quot;condition&quot;:&quot;" + condition
                + "&quot;}</JsonProperty></mxCell>";
    }

    static GitleeFlow flow(String id, String xml) {
        GitleeFlow f = new GitleeFlow();
        f.setId(id);
        f.setName("dbverify-" + id);
        f.setXml(xml);
        return f;
    }

    static final Pattern ITEM = Pattern.compile("item-(\\d+)");

    static Set<Integer> outputItems(Env env, String flowId) {
        Set<Integer> items = new HashSet<>();
        for (String json : env.jdbc.queryForList(
                "select data_json from sp_execution_output where flow_id=?", String.class, flowId)) {
            Matcher m = ITEM.matcher(json == null ? "" : json);
            if (m.find()) items.add(Integer.parseInt(m.group(1)));
        }
        return items;
    }

    static long outputRows(Env env, String flowId) {
        return env.count("select count(*) from sp_execution_output where flow_id=?", flowId);
    }

    /** 子进程入口：真实跑完整流程（限速 3ms/条），父进程在约 40% 时 kill -9。 */
    static void childRun(String url, String scope, String flowId) throws Exception {
        // 复用 Env 但不删库：直接以已有 url 装配
        Cfg.url = url;
        PaceExecutor.sleepMs = 3;
        PaceExecutor.failFrom = -1;
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(Cfg.class);
        try {
            JdbcTemplate jdbc = ctx.getBean(JdbcTemplate.class);
            ctx.getBean(SchemaInitializer.class).run(null);
            // 借 Env 的组装逻辑需要 Env 实例；此处手工复用同一路径
            EnvShim shim = new EnvShim(ctx, jdbc);
            // 进度自报：父进程据此在约40%时 kill -9（沙箱 loopback TCP 不可用，
            // H2 AUTO_SERVER/TCP 多进程共享走不通，故父进程关库、子进程独占文件库）
            Thread monitor = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        System.out.println("PROGRESS=" + PaceExecutor.progress.get());
                        System.out.flush();
                        Thread.sleep(100);
                    } catch (Exception e) {
                        return;
                    }
                }
            });
            monitor.setDaemon(true);
            monitor.start();
            List<GitleeOutput> outputs = shim.gitlee.run(flow(flowId, flowXml(scope, "skip")), new HashMap<>());
            System.out.println("CHILD_DONE outputs=" + outputs.size());
            System.out.flush();
        } finally {
            ctx.close();
        }
    }

    /** childRun 的组装垫片：与 Env 相同的 bean 接线（不删库）。 */
    static class EnvShim {
        final Gitlee gitlee;
        final DedupService dedup;

        EnvShim(AnnotationConfigApplicationContext ctx, JdbcTemplate jdbc) throws Exception {
            CheckpointService cp = ctx.getBean(CheckpointService.class);
            ExecutionOutputService out = ctx.getBean(ExecutionOutputService.class);
            dedup = ctx.getBean(DedupService.class);
            ExecutionRecordService rec = ctx.getBean(ExecutionRecordService.class);
            setField(rec, "recordEnabled", true);
            setField(rec, "recordTest", true);
            setField(out, "persistMaxRows", 10000);
            DefaultExpressionEngine engine = new DefaultExpressionEngine();
            setField(engine, "functionExecutors", List.of(
                    new Base64FunctionExecutor(), new DateFunctionExecutor(),
                    new ExtractFunctionExecutor(), new FileFunctionExecutor(),
                    new JsonFunctionExecutor(), new ListFunctionExecutor(),
                    new RandomFunctionExecutor(), new StringFunctionExecutor(),
                    new UrlFunctionExecutor()));
            setField(engine, "functionExtensions", List.of(
                    new ArrayFunctionExtension(), new DateFunctionExtension(),
                    new ElementFunctionExtension(), new ElementsFunctionExtension(),
                    new ListFunctionExtension(), new ObjectFunctionExtension(),
                    new ResponseFunctionExtension(), new StringFunctionExtension()));
            invokePrivate(engine, "init");
            VariableExecutor variable = new VariableExecutor();
            setField(variable, "engine", engine);
            OutputExecutor output = new OutputExecutor();
            setField(output, "engine", engine);
            gitlee = new Gitlee();
            // 生产默认：dedup 异步 isThread=true，不做同步注册绕行
            DedupExecutor dedupExec = new DedupExecutor(engine, dedup);
            setField(gitlee, "executors", List.of(new StartExecutor(), new PaceExecutor(),
                    variable, dedupExec, output));
            setField(gitlee, "engine", engine);
            setField(gitlee, "executionRecordService", rec);
            setField(gitlee, "checkpointService", cp);
            setField(gitlee, "executionOutputService", out);
            setField(gitlee, "dedupService", dedup);
            setField(gitlee, "debugMaxConcurrent", 4);
            setField(gitlee, "debugTimeoutMs", 120000L);
            setField(gitlee, "failureRateThreshold", 0.5);
            setField(gitlee, "failureRateMinSamples", 20);
            setField(gitlee, "maxThreads", 32);
            // queueCapacity 生产默认 0（有界队列+背压），不调大绕行
            invokePrivate(gitlee, "init");
        }
    }

    /* ================= 场景 1：杀进程续爬 ================= */

    static void scenario1KillAndResume(Path dir) throws Exception {
        System.out.println("---- 场景1 杀进程续爬 / checkpoint 续爬 ----");
        String scope = "s1-kill";
        String flowId = "flow-kill";
        String url;
        try (Env init = new Env(dir, "s1")) {
            url = init.url();
        } // 关库释放文件锁，子进程独占（类 MySQL 服务存活、应用进程被杀）
        String java = System.getProperty("java.home") + "/bin/java";
        File childLog = dir.resolve("child.log").toFile();
        Process child = new ProcessBuilder(java, "-Dfile.encoding=UTF-8",
                "-cp", System.getProperty("java.class.path"),
                DbIntegrationVerifyTest.class.getName(), "child-run", url, scope, flowId)
                .redirectErrorStream(true).redirectOutput(childLog).start();
        long progress = 0;
        long deadline = System.currentTimeMillis() + 180_000;
        Pattern progressPattern = Pattern.compile("PROGRESS=(\\d+)");
        while (System.currentTimeMillis() < deadline) {
            if (childLog.exists()) {
                Matcher m = progressPattern.matcher(Files.readString(childLog.toPath()));
                while (m.find()) progress = Long.parseLong(m.group(1));
            }
            if (progress >= 400 || !child.isAlive()) break;
            Thread.sleep(50);
        }
        check("1A 子进程跑到约40%（pace进度>=400）", progress >= 400 && child.isAlive(),
                "progressAtKillTrigger=" + progress + " childAlive=" + child.isAlive());
        child.destroyForcibly(); // Linux 上即 SIGKILL
        boolean exited = child.waitFor(30, TimeUnit.SECONDS);
        check("1A kill -9 真实杀死子进程", exited && child.exitValue() != 0,
                "exitValue=" + (exited ? child.exitValue() : "timeout")
                        + " (137=128+SIGKILL)");
        try (Env env = new Env(dir, "s1", true)) {
            long markedAfterKill = env.dedupService.count(scope);
            long checkpoints = env.count(
                    "select count(*) from sp_execution_checkpoint where flow_id=?", flowId);
            long outputsAfterKill = outputRows(env, flowId);
            eq("1A kill后 checkpoint 行数（checkpoint 只在 finishRecord 落库）", 0L, checkpoints);
            eq("1A kill后已落库输出行数（输出只在 finishRecord 落库）", 0L, outputsAfterKill);
            eq("1A kill后去重标记行数（标记延迟到输出落库后 flush，kill 时未落库）",
                    0L, markedAfterKill);
            System.out.println("     1A markedAfterKill=" + markedAfterKill
                    + " childLog=" + childLog);

            // 重启续爬：无 checkpoint 可 resume，整流程重跑；标记未落库故全部重新采集
            PaceExecutor.sleepMs = 0;
            PaceExecutor.failFrom = -1;
            env.gitlee.run(flow(flowId, flowXml(scope, "skip")), new HashMap<>());
            Set<Integer> items = outputItems(env, flowId);
            long rows = outputRows(env, flowId);
            eq("1A 重启后输出行数 = 1000-已标记数（关系断言）",
                    1000 - markedAfterKill, rows);
            eq("1A 重启后 distinct item 数 = 输出行数（无重复）",
                    rows, (long) items.size());
            check("1A 最终恰好1000条、无重无漏", items.size() == 1000,
                    "distinct=" + items.size() + " rows=" + rows
                            + " 丢失=" + (1000 - items.size())
                            + "（标记延迟 flush 后 kill 不丢数据）");

            // 1A' 对照：dedup strategy=update 重跑可补齐 distinct（代价：全量重出）
            env.gitlee.run(flow(flowId, flowXml(scope, "update")), new HashMap<>());
            Set<Integer> items2 = outputItems(env, flowId);
            check("1A' dedup=update 重跑后 distinct 补齐1000", items2.size() == 1000,
                    "distinct=" + items2.size() + " totalRows=" + outputRows(env, flowId));

            check("1E sp_execution_record.status 列长 >= PARTIALLY_SUCCEEDED(19)",
                    env.statusColumnLength >= 19,
                    "columnLength=" + env.statusColumnLength
                            + "（SchemaInitializer 与 db/gitleeflow.sql 均为 varchar(32)，"
                            + "存量库启动自动补宽，harness 未做任何加宽）");
            // ---- 1B: 优雅失败（i>=400 持续失败触发失败率停批）-> checkpoint -> restart 续爬 ----
            runFailureThenResume(env, "s1-restart", "flow-restart", "restart", true);
            // ---- 1C: 同上 -> from_failure 续爬 ----
            runFailureThenResume(env, "s1-fromfail", "flow-fromfail", "from_failure", false);
        }
        // ---- 1D: dedup 异步（生产默认 isThread=true）+ 失败率停批不死锁且 finishRecord 执行 ----
        try (Env env = new Env(dir, "s1-async")) {
            PaceExecutor.sleepMs = 0;
            PaceExecutor.failFrom = 400;
            Thread probe = new Thread(() -> {
                try {
                    env.gitlee.run(flow("flow-async", flowXml("s1-async", "skip")), new HashMap<>());
                } catch (Exception ignored) {
                }
            }, "dbverify-deadlock-probe");
            probe.setDaemon(true);
            long t0 = System.currentTimeMillis();
            probe.start();
            probe.join(30_000);
            PaceExecutor.failFrom = -1;
            long asyncCheckpoints = env.count(
                    "select count(*) from sp_execution_checkpoint where flow_id='flow-async'");
            long asyncOutputs = outputRows(env, "flow-async");
            check("1D dedup异步+失败率停批后30s内返回且 finishRecord 已落 checkpoint/输出",
                    !probe.isAlive() && asyncCheckpoints >= 1 && asyncOutputs > 0,
                    "aliveAfter30s=" + probe.isAlive() + " elapsedMs="
                            + (System.currentTimeMillis() - t0)
                            + " checkpointRows=" + asyncCheckpoints
                            + " outputRows=" + asyncOutputs);
        }
    }

    static void runFailureThenResume(Env env, String scope, String flowId, String mode,
                                     boolean expectComplete) throws Exception {
        PaceExecutor.sleepMs = 0;
        PaceExecutor.failFrom = 400;
        env.gitlee.run(flow(flowId, flowXml(scope, "skip")), new HashMap<>());
        PaceExecutor.failFrom = -1;
        long firstRows = outputRows(env, flowId);
        Set<Integer> firstItems = outputItems(env, flowId);
        String cpId = env.jdbc.queryForObject(
                "select id from sp_execution_checkpoint where flow_id=? and status='READY'",
                String.class, flowId);
        ExecutionCheckpoint cp = env.checkpointRepo.findById(cpId).orElseThrow();
        System.out.println("     1" + (expectComplete ? "B" : "C") + " firstRows=" + firstRows
                + " checkpoint=" + cpId + " failedNode=" + cp.getFailedNodeId()
                + " loopProgress=" + cp.getLoopProgressJson()
                + " completed=" + cp.getCompletedNodesJson());
        check("1" + (expectComplete ? "B" : "C") + " 失败后 checkpoint 已落库且 READY",
                cpId != null, "checkpointId=" + cpId);
        check("1" + (expectComplete ? "B" : "C") + " 首跑已落库部分输出（约40%）",
                firstRows >= 300 && firstRows < 500, "firstRows=" + firstRows);

        String owner = UUID.randomUUID().toString();
        Long token = env.checkpointService.acquireLease(cpId, owner);
        check("1" + (expectComplete ? "B" : "C") + " resume 前抢租约成功", token != null,
                "token=" + token);
        Map<String, Object> result = env.gitlee.resumeCheckpoint(cp, mode, owner, token);
        Set<Integer> items = outputItems(env, flowId);
        long rows = outputRows(env, flowId);
        String status = env.jdbc.queryForObject(
                "select status from sp_execution_checkpoint where id=?", String.class, cpId);
        System.out.println("     resume mode=" + mode + " result=" + result
                + " totalRows=" + rows + " distinct=" + items.size());
        eq("1" + (expectComplete ? "B" : "C") + " checkpoint 已 CONSUMED", "CONSUMED", status);
        eq("1" + (expectComplete ? "B" : "C") + " 无重复输出（distinct=rows）",
                rows, (long) items.size());
        check("1" + (expectComplete ? "B" : "C") + " mode=" + mode + " 续爬后恰好1000条、无重无漏",
                items.size() == 1000,
                "distinct=" + items.size() + " rows=" + rows + " firstRows=" + firstRows
                        + " resumeSuccess=" + result.get("success")
                        + " resumeOutputCount=" + result.get("outputCount"));
    }

    /* ================= 场景 2：并发 resume + fencing ================= */

    static ExecutionCheckpoint newCheckpoint(Env env, String id, String flowId, String xml) {
        ExecutionCheckpoint cp = new ExecutionCheckpoint();
        cp.setId(id);
        cp.setExecutionId("exec-" + id);
        cp.setFlowId(flowId);
        cp.setFlowName("dbverify");
        cp.setFlowXml(xml);
        cp.setStatus(ExecutionCheckpoint.STATUS_READY);
        cp.setFailedNodeId("6");
        cp.setVariablesJson("{}");
        cp.setCompletedNodesJson("[]");
        cp.setLoopProgressJson("{}");
        cp.setLeaseVersion(0L);
        cp.setCreateDate(new Date());
        cp.setUpdateDate(new Date());
        return env.checkpointRepo.save(cp);
    }

    static void scenario2Fencing(Path dir) throws Exception {
        System.out.println("---- 场景2 并发 resume + fencing ----");
        try (Env env = new Env(dir, "s2")) {
            String trivialXml = flowXml("s2-scope", "skip");

            // 2A: 10 轮 x 4 线程并发抢同一 checkpoint 租约，每轮恰一个成功
            int roundsOk = 0;
            for (int round = 0; round < 10; round++) {
                String cpId = "cprace" + round;
                newCheckpoint(env, cpId, "flow-race", trivialXml);
                ExecutorService pool = Executors.newFixedThreadPool(4);
                CountDownLatch gate = new CountDownLatch(1);
                List<Future<Long>> futures = new ArrayList<>();
                for (int t = 0; t < 4; t++) {
                    String owner = "owner-" + round + "-" + t;
                    futures.add(pool.submit(() -> {
                        gate.await();
                        return env.checkpointService.acquireLease(cpId, owner);
                    }));
                }
                gate.countDown();
                int winners = 0;
                for (Future<Long> f : futures) {
                    if (f.get(30, TimeUnit.SECONDS) != null) winners++;
                }
                pool.shutdownNow();
                if (winners == 1) roundsOk++;
                else System.out.println("     round " + round + " winners=" + winners);
            }
            eq("2A 并发抢租约 10轮x4线程 每轮恰一个成功", 10, roundsOk);

            // 2B: fencing —— 老持有者租约被抢后写 checkpoint/续期/释放全被拒
            newCheckpoint(env, "cp-fence", "flow-fence", trivialXml);
            Long tokenA = env.checkpointService.acquireLease("cp-fence", "owner-A");
            check("2B A 抢租约成功", tokenA != null, "tokenA=" + tokenA);
            // 模拟租约到期（真实等待 30min 不可行；直接改 lease_until 到过去，等价于时间流逝）
            env.jdbc.update("update sp_execution_checkpoint set lease_until=? where id=?",
                    new Date(System.currentTimeMillis() - 1000), "cp-fence");
            Long tokenB = env.checkpointService.acquireLease("cp-fence", "owner-B");
            check("2B 租约过期后 B 抢占成功且 token 递增",
                    tokenB != null && tokenA != null && tokenB > tokenA,
                    "tokenA=" + tokenA + " tokenB=" + tokenB);
            check("2B 老持有者 A markConsumed（写 checkpoint）被拒",
                    !env.checkpointService.markConsumed("cp-fence", "exec-A", "owner-A", tokenA),
                    "markConsumed=false");
            check("2B 老持有者 A renewLease 被拒",
                    !env.checkpointService.renewLease("cp-fence", "owner-A", tokenA), "renew=false");
            check("2B 老持有者 A releaseLease 被拒（释放不了 B 的租约）",
                    !env.checkpointService.releaseLease("cp-fence", "owner-A", tokenA),
                    "release=false");
            check("2B 老持有者 A 重新 acquire 被拒（B 租约未过期）",
                    env.checkpointService.acquireLease("cp-fence", "owner-A") == null, "acquire=null");
            String st = env.jdbc.queryForObject(
                    "select status from sp_execution_checkpoint where id='cp-fence'", String.class);
            String leaseOwner = env.jdbc.queryForObject(
                    "select lease_owner from sp_execution_checkpoint where id='cp-fence'", String.class);
            eq("2B checkpoint 仍 READY（未被 A 写坏）", "READY", st);
            eq("2B 租约持有者仍为 B", "owner-B", leaseOwner);
            check("2B B renewLease 成功", env.checkpointService.renewLease("cp-fence", "owner-B", tokenB),
                    "renew=true");
            check("2B B markConsumed 成功",
                    env.checkpointService.markConsumed("cp-fence", "exec-B", "owner-B", tokenB),
                    "markConsumed=true");
            check("2B 消费后 A markConsumed 仍被拒",
                    !env.checkpointService.markConsumed("cp-fence", "exec-A2", "owner-A", tokenA),
                    "markConsumed=false");
            check("2B 消费后任何人 acquire 被拒（状态非 READY）",
                    env.checkpointService.acquireLease("cp-fence", "owner-C") == null, "acquire=null");
            check("2B 无 token markConsumed 被拒",
                    !env.checkpointService.markConsumed("cp-fence", "exec-X", null, null),
                    "markConsumed=false");

            // 2C: 并发 resume 全流程（镜像 ExecutionRecordController: acquire -> resumeCheckpoint）
            // 流程为 1000 条循环但去重 scope 已预标记全部，胜者输出 0 条；
            // 改用单条输出流程验证只跑一次：loopCount 固定 1000 不适用，单独构造小流程。
            for (int round = 0; round < 5; round++) {
                String flowId = "flow-resume-" + round;
                String cpId = "cp-resume-" + round;
                ExecutionCheckpoint cp = newCheckpoint(env, cpId, flowId, smallFlowXml());
                ExecutorService pool = Executors.newFixedThreadPool(2);
                CountDownLatch gate = new CountDownLatch(1);
                Callable<Map<String, Object>> task = () -> {
                    gate.await();
                    String owner = UUID.randomUUID().toString();
                    Long token = env.checkpointService.acquireLease(cpId, owner);
                    if (token == null) return Map.of("acquired", false);
                    Map<String, Object> r = new HashMap<>(
                            env.gitlee.resumeCheckpoint(cp, "restart", owner, token));
                    r.put("acquired", true);
                    return r;
                };
                Future<Map<String, Object>> f1 = pool.submit(task);
                Future<Map<String, Object>> f2 = pool.submit(task);
                gate.countDown();
                Map<String, Object> r1 = f1.get(60, TimeUnit.SECONDS);
                Map<String, Object> r2 = f2.get(60, TimeUnit.SECONDS);
                pool.shutdownNow();
                int acquired = (Boolean.TRUE.equals(r1.get("acquired")) ? 1 : 0)
                        + (Boolean.TRUE.equals(r2.get("acquired")) ? 1 : 0);
                long rows = outputRows(env, flowId);
                String status = env.jdbc.queryForObject(
                        "select status from sp_execution_checkpoint where id=?", String.class, cpId);
                check("2C 并发 resume 第" + round + "轮只跑一个",
                        acquired == 1 && rows == 1 && "CONSUMED".equals(status),
                        "acquired=" + acquired + " outputRows=" + rows + " status=" + status);
            }
        }
    }

    /** 单条输出小流程：start -> variable -> output */
    static String smallFlowXml() {
        return "<mxGraphModel><root>"
                + "<mxCell id=\"0\"><JsonProperty as=\"data\">"
                + "{&quot;flowName&quot;:&quot;dbverify-small&quot;,&quot;threadCount&quot;:&quot;1&quot;}"
                + "</JsonProperty></mxCell>"
                + "<mxCell id=\"1\" parent=\"0\"/>"
                + cell("2", "start", "{&quot;shape&quot;:&quot;start&quot;}")
                + cell("4", "var", "{&quot;shape&quot;:&quot;variable&quot;,"
                        + "&quot;variable-name&quot;:[&quot;itemKey&quot;],"
                        + "&quot;variable-value&quot;:[&quot;item-0&quot;]}")
                + cell("6", "output", "{&quot;shape&quot;:&quot;output&quot;,"
                        + "&quot;output-name&quot;:[&quot;item&quot;],"
                        + "&quot;output-value&quot;:[&quot;${itemKey}&quot;]}")
                + edge("102", "2", "4", "")
                + edge("104", "4", "6", "")
                + "</root></mxGraphModel>";
    }

    /* ================= 场景 3：增量导出并发写入 ================= */

    static ExecutionOutput outRow(String id, String exec, String flow, int idx, long t, String k) {
        ExecutionOutput r = new ExecutionOutput();
        r.setId(id);
        r.setExecutionId(exec);
        r.setFlowId(flow);
        r.setNodeId("6");
        r.setNodeName("output");
        r.setRowIndex(idx);
        r.setDataJson("{\"k\":\"" + k + "\"}");
        r.setIdempotencyKey(exec + ":" + idx);
        r.setCreateDate(new Date(t));
        return r;
    }

    @SuppressWarnings("unchecked")
    static List<String> rowKeys(Map<String, Object> page) {
        List<String> keys = new ArrayList<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) page.get("rows")) {
            keys.add(String.valueOf(row.get("k")));
        }
        return keys;
    }

    /** 沿 cursor 拉完一轮增量；onFirstPage 在首拉后执行（并发写入注入点）。 */
    static List<String> drain(Env env, String flow, int size, Long since, long startMillis,
                              Runnable onFirstPage, Map<String, Object> lastPageOut) throws Exception {
        return drain(env, flow, size, since, startMillis, onFirstPage, lastPageOut, null);
    }

    static List<String> drain(Env env, String flow, int size, Long since, long startMillis,
                              Runnable onFirstPage, Map<String, Object> lastPageOut,
                              List<String> firstPageOut) throws Exception {
        List<String> all = new ArrayList<>();
        String cursor = null;
        boolean first = true;
        for (int guard = 0; guard < 1000; guard++) {
            Map<String, Object> page = env.outputService.query(null, flow, 1, size, cursor, since,
                    startMillis);
            all.addAll(rowKeys(page));
            if (first && firstPageOut != null) firstPageOut.addAll(rowKeys(page));
            cursor = (String) page.get("nextCursor");
            lastPageOut.clear();
            lastPageOut.putAll(page);
            if (first && onFirstPage != null) onFirstPage.run();
            first = false;
            if (cursor == null) return all;
            Thread.sleep(5);
        }
        throw new IllegalStateException("drain guard exceeded");
    }

    static void scenario3Incremental(Path dir) throws Exception {
        System.out.println("---- 场景3 增量导出并发写入 ----");
        final long T0 = 1_700_000_000_000L; // 整秒
        try (Env env = new Env(dir, "s3")) {
            String flow = "flow-inc";
            List<ExecutionOutput> seed = new ArrayList<>();
            seed.add(outRow("r-before", "e0", flow, 0, T0 - 1000, "before-since"));
            seed.add(outRow("r-atsince", "e1", flow, 0, T0, "at-since"));
            for (int i = 0; i < 98; i++) {
                seed.add(outRow(String.format("r%03d", i), "e1", flow, i + 1,
                        T0 + 1000 + (i % 8) * 1000L, "init-" + i));
            }
            seed.add(outRow("r-untilminus", "e1", flow, 99, T0 + 9000, "at-until-minus-1s"));
            seed.add(outRow("r-atuntil", "e2", flow, 0, T0 + 10_000, "at-until"));
            env.outputRepo.saveAll(seed);

            // 首轮：since=T0, start=T0+10400 -> until=T0+10000；首拉后并发写入 50 新 + 20 更新
            ExecutorService writer = Executors.newSingleThreadExecutor();
            Map<String, Object> last = new HashMap<>();
            List<String> firstPage = new ArrayList<>();
            List<String> round1 = drain(env, flow, 30, T0, T0 + 10_400, () -> {
                Future<?> f = writer.submit(() -> {
                    List<ExecutionOutput> fresh = new ArrayList<>();
                    for (int i = 0; i < 50; i++) {
                        fresh.add(outRow("n" + i, "e3", flow, i, T0 + 10_000 + (i % 5) * 1000L,
                                "new-" + i));
                    }
                    env.outputRepo.saveAll(fresh);
                    // 更新语义：ExecutionOutput 无原地更新路径；saveOutputs 为同 execution
                    // 先删后写（新 id、新 createDate、同 idempotency_key）——此处等价模拟：
                    // 删 20 条已导出旧行，插入 v2 新行（createDate 在窗口上界之后）
                    for (int i = 0; i < 20; i++) {
                        env.jdbc.update("delete from sp_execution_output where id=?",
                                String.format("r%03d", i));
                        env.outputRepo.save(outRow("u" + i, "e1", flow, i + 1, T0 + 11_000,
                                "upd-" + i));
                    }
                    return null;
                });
                try {
                    f.get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }, last, firstPage);
            writer.shutdownNow();

            Set<String> r1 = new HashSet<>(round1);
            // 更新=删旧行+插新行：首拉后被删的 20 条 init 中，尚未翻到的不会出现在首轮
            // （快照窗口防的是新行混入，不隔离窗口内删除），其 v2 在第二轮以 upd 出现，不丢数据。
            Set<String> deletedNotYetPaged = new HashSet<>();
            for (int i = 0; i < 20; i++) {
                if (!firstPage.contains("init-" + i)) deletedNotYetPaged.add("init-" + i);
            }
            System.out.println("     3 firstPage=" + firstPage.size()
                    + " deletedNotYetPaged=" + deletedNotYetPaged.size());
            eq("3 首轮行数 = 100-被删且未翻到数", 100 - deletedNotYetPaged.size(), round1.size());
            check("3 首轮缺失仅为被删未翻到行（无其他漏行）",
                    deletedNotYetPaged.stream().noneMatch(r1::contains)
                            && r1.containsAll(java.util.stream.IntStream.range(20, 98)
                                    .mapToObj(i -> "init-" + i).toList()),
                    "deletedNotYetPaged=" + deletedNotYetPaged.size());
            eq("3 首轮无重复", round1.size(), r1.size());
            check("3 首轮含水位边界 at-since（恰在 since）", r1.contains("at-since"), "");
            check("3 首轮含 at-until-minus-1s", r1.contains("at-until-minus-1s"), "");
            check("3 首轮不含 at-until（恰在上界秒，留到下轮）", !r1.contains("at-until"), "");
            check("3 首轮不含 before-since", !r1.contains("before-since"), "");
            check("3 首轮不含并发写入的新行/更新行",
                    r1.stream().noneMatch(k -> k.startsWith("new-") || k.startsWith("upd-")),
                    "leaked=" + r1.stream().filter(k -> k.startsWith("new-") || k.startsWith("upd-")).count());
            eq("3 首轮末页 nextWatermark=until", T0 + 10_000, last.get("nextWatermark"));
            eq("3 首轮 snapshotUntil 整秒对齐", T0 + 10_000, last.get("snapshotUntil"));

            // 第二轮：since=nextWatermark，start=T0+20400 -> until=T0+20000
            Map<String, Object> last2 = new HashMap<>();
            List<String> round2 = drain(env, flow, 25, T0 + 10_000, T0 + 20_400, null, last2);
            Set<String> r2 = new HashSet<>(round2);
            long newCount = r2.stream().filter(k -> k.startsWith("new-")).count();
            long updCount = r2.stream().filter(k -> k.startsWith("upd-")).count();
            eq("3 第二轮恰含 50 新行", 50L, newCount);
            eq("3 第二轮恰含 20 更新行（新行语义，见注释）", 20L, updCount);
            check("3 第二轮含 at-until 边界行恰一次",
                    r2.contains("at-until") && round2.stream().filter("at-until"::equals).count() == 1,
                    "");
            eq("3 第二轮总行数 71=50+20+1", 71, round2.size());
            eq("3 第二轮无重复", round2.size(), r2.size());
            check("3 第二轮不重拉首轮行（水位不回退/不重叠）",
                    r2.stream().noneMatch(k -> k.startsWith("init-")
                            || k.equals("at-since") || k.equals("at-until-minus-1s")), "");
            eq("3 第二轮 nextWatermark", T0 + 20_000, last2.get("nextWatermark"));
            check("3 被删未翻到行的 v2 在第二轮补齐（更新不丢数据）",
                    deletedNotYetPaged.stream()
                            .map(k -> "upd-" + k.substring("init-".length()))
                            .allMatch(r2::contains),
                    "missingV2=" + deletedNotYetPaged.stream()
                            .map(k -> "upd-" + k.substring("init-".length()))
                            .filter(k -> !r2.contains(k)).count());

            // 第三轮：无新数据，应 0 行（边界行不重复投递）
            Map<String, Object> last3 = new HashMap<>();
            List<String> round3 = drain(env, flow, 25, T0 + 20_000, T0 + 30_400, null, last3);
            eq("3 第三轮 0 行（不重不漏收敛）", 0, round3.size());
            eq("3 第三轮 nextWatermark", T0 + 30_000, last3.get("nextWatermark"));

            // 中间页水位不推进（单独验证）
            Map<String, Object> p1 = env.outputService.query(null, flow, 1, 10, null, T0, T0 + 10_400);
            eq("3 中间页 nextWatermark 保持原 since", T0, p1.get("nextWatermark"));
            check("3 中间页有 nextCursor", p1.get("nextCursor") != null, "");
        }
    }

    /* ================= 场景 4：键集游标翻页 ================= */

    static void scenario4CursorPaging(Path dir) throws Exception {
        System.out.println("---- 场景4 键集游标翻页（1000条同秒） ----");
        final long T0 = 1_700_100_000_000L;
        try (Env env = new Env(dir, "s4")) {
            String flow = "flow-cursor";
            // 10 个执行 x 100 行，createDate 同一秒、rowIndex 跨执行重复，
            // (createDate,rowIndex) 大量并列，只能靠 id tiebreaker 定全序
            List<ExecutionOutput> seed = new ArrayList<>();
            List<String> expectedOrder = new ArrayList<>();
            for (int e = 0; e < 10; e++) {
                for (int i = 0; i < 100; i++) {
                    String id = String.format("id-%02d-%03d", e, i);
                    seed.add(outRow(id, "exec" + e, flow, i, T0, id));
                }
            }
            // 期望全序：rowIndex asc, id asc
            seed.stream()
                    .sorted(Comparator.comparing(ExecutionOutput::getRowIndex)
                            .thenComparing(ExecutionOutput::getId))
                    .forEach(r -> expectedOrder.add(r.getId()));
            // 乱序插入，避免插入顺序冒充排序
            List<ExecutionOutput> shuffled = new ArrayList<>(seed);
            java.util.Collections.shuffle(shuffled, new java.util.Random(42));
            env.outputRepo.saveAll(shuffled);

            ExecutorService writer = Executors.newSingleThreadExecutor();
            Map<String, Object> last = new HashMap<>();
            List<String> got = drain(env, flow, 37, T0, T0 + 10_400, () -> {
                // 翻页期间并发写入 50 行：createDate 在快照上界及之后
                // （真实写入 createDate=now>=until，当前秒整体留到下一轮）
                Future<?> f = writer.submit(() -> {
                    List<ExecutionOutput> fresh = new ArrayList<>();
                    for (int i = 0; i < 50; i++) {
                        fresh.add(outRow("late-" + i, "execLate", flow, i,
                                T0 + 10_000 + (i % 2) * 1000L, "late-" + i));
                    }
                    env.outputRepo.saveAll(fresh);
                    return null;
                });
                try {
                    f.get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }, last);
            writer.shutdownNow();

            eq("4 翻页总行数恰1000", 1000, got.size());
            eq("4 原1000条各出现恰一次（distinct=1000）", 1000, new HashSet<>(got).size());
            check("4 顺序与 (createDate,rowIndex,id) 全序一致", got.equals(expectedOrder),
                    "first=" + got.subList(0, Math.min(3, got.size()))
                            + " last=" + got.subList(Math.max(0, got.size() - 3), got.size()));
            check("4 翻页期间新行不混入本轮",
                    got.stream().noneMatch(k -> k.startsWith("late-")), "");
            eq("4 末页 nextWatermark=until", T0 + 10_000, last.get("nextWatermark"));

            Map<String, Object> last2 = new HashMap<>();
            List<String> next = drain(env, flow, 37, T0 + 10_000, T0 + 20_400, null, last2);
            eq("4 下一轮恰拉到并发写入的50行", 50, next.size());
            eq("4 下一轮无重复", 50, new HashSet<>(next).size());
        }
    }

    /* ================= 场景 5：emoji / 时区 / 秒精度 ================= */

    static void scenario5EmojiTimezone(Path dir) throws Exception {
        System.out.println("---- 场景5 emoji(utf8mb4等价) / Asia/Shanghai 时区边界 ----");
        try (Env env = new Env(dir, "s5")) {
            // 四字节 emoji：😀 U+1F600、𝄞 U+1D11E、𐍈 U+10348（均为代理对）
            String emoji = "标题😀𝄞𐍈end";
            GitleeOutput out = new GitleeOutput();
            out.setNodeId("6");
            out.setNodeName("输出😀");
            out.addOutput("title", emoji);
            env.outputService.saveOutputs("exec-emoji", "flow-emoji", List.of(out));
            String json = env.jdbc.queryForObject(
                    "select data_json from sp_execution_output where execution_id='exec-emoji'",
                    String.class);
            String nodeName = env.jdbc.queryForObject(
                    "select node_name from sp_execution_output where execution_id='exec-emoji'",
                    String.class);
            check("5 四字节emoji data_json 存取往返一致", json != null && json.contains(emoji),
                    "dataJson=" + json + " codePoints=" + emoji.codePointCount(0, emoji.length()));
            eq("5 四字节emoji node_name 往返一致", "输出😀", nodeName);
            // 幂等重存：同 execution 再 saveOutputs 应不产生重复行且不抛错
            String resaveError = null;
            try {
                env.outputService.saveOutputs("exec-emoji", "flow-emoji", List.of(out));
            } catch (Exception e) {
                resaveError = e.getClass().getSimpleName() + ": "
                        + String.valueOf(e.getMessage()).substring(0,
                                Math.min(160, String.valueOf(e.getMessage()).length()));
            }
            check("5 saveOutputs 同execution重存幂等不抛错", resaveError == null,
                    "error=" + resaveError
                            + "（bulk delete 先删后 insert+flush，不撞 idempotency_key 唯一索引；"
                            + "异常在 saveOutputs 内捕获不外抛）");
            eq("5 重存后仍1行（失败时事务回滚保留原行）", 1L,
                    env.count("select count(*) from sp_execution_output where execution_id='exec-emoji'"));
            // 唯一索引兜底：直插同 idempotency_key 应被拒
            boolean dupRejected = false;
            try {
                env.jdbc.update("insert into sp_execution_output(id,execution_id,flow_id,row_index,"
                        + "data_json,idempotency_key,create_date) values(?,?,?,?,?,?,?)",
                        "dup1", "exec-emoji", "flow-emoji", 0, "{}", "exec-emoji:0", new Date());
            } catch (Exception e) {
                dupRejected = true;
            }
            check("5 idempotency_key 唯一索引拒绝重复直插", dupRejected, "");

            // Asia/Shanghai 午夜边界：2026-12-26 00:00:00+08:00
            long midnight = java.time.LocalDateTime.of(2026, 12, 26, 0, 0, 0)
                    .atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
            String flow = "flow-tz";
            env.outputRepo.saveAll(List.of(
                    outRow("tz-before", "etz", flow, 0, midnight - 1000, "before-midnight"),
                    outRow("tz-at", "etz", flow, 1, midnight, "at-midnight"),
                    outRow("tz-after", "etz", flow, 2, midnight + 1000, "after-midnight")));
            Map<String, Object> last = new HashMap<>();
            List<String> day = drain(env, flow, 10, midnight, midnight + 86_400_000L + 400, null, last);
            check("5 上海时区午夜边界：at/after 入选、before 排除",
                    day.equals(List.of("at-midnight", "after-midnight")), "got=" + day);
            Date readBack = env.jdbc.queryForObject(
                    "select create_date from sp_execution_output where id='tz-at'", Date.class);
            eq("5 create_date epoch 往返一致（JVM TZ=Asia/Shanghai）",
                    midnight, readBack == null ? null : readBack.getTime());

            // datetime 秒精度差异探针：写入带毫秒时刻，读回看毫秒是否保留
            long withMillis = midnight + 123;
            env.outputRepo.save(outRow("tz-ms", "etz", flow, 3, withMillis, "with-millis"));
            Date msBack = env.jdbc.queryForObject(
                    "select create_date from sp_execution_output where id='tz-ms'", Date.class);
            System.out.println("     5 秒精度探针: wrote=" + withMillis + " read="
                    + (msBack == null ? null : msBack.getTime())
                    + " (H2 datetime 保留毫秒；MySQL datetime(0) 会取整到秒——差异见报告)");
            check("5 秒精度探针已记录（不断言 H2=MySQL）", msBack != null,
                    "millisRetained=" + (msBack != null && msBack.getTime() == withMillis));
        }
    }
}
