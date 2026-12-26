package org.gitlee.flow.utils;

import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 线程池：有界待执行队列（满时 submit 阻塞背压）+ 调度线程分发。
 * shutdown() 等全部已提交任务完成；shutdownNow() 真停：丢弃排队任务并
 * interrupt 全部执行线程（配合 GitleeContext 取消钩子断开 HTTP/SQL/浏览器）。
 */
public class ThreadPool implements Runnable {

	private final ThreadPoolExecutor executor;
	private final LinkedBlockingQueue<ExecutingRunnable> threadQueue;
	private final LinkedBlockingQueue<ExecutingRunnable> executingQueue;
	private volatile boolean running = true;
	private volatile boolean stoppedNow = false;

	private ThreadPool(int nThreads) {
		this(nThreads, 0);
	}

	/**
	 * @param queueCapacity 待执行任务队列容量（有界，满时 submit 阻塞形成背压）；
	 *                      &lt;=0 时自动取 nThreads*8（原行为）
	 */
	private ThreadPool(int nThreads, int queueCapacity) {
		executingQueue = new LinkedBlockingQueue<>();
		threadQueue = new LinkedBlockingQueue<>(queueCapacity > 0 ? queueCapacity : Math.max(8, nThreads << 3));
		AtomicInteger seq = new AtomicInteger();
		ThreadFactory factory = runnable -> {
			Thread thread = new Thread(runnable, "gitlee-pool-" + seq.incrementAndGet());
			thread.setDaemon(true);
			return thread;
		};
		// 实际线程数=提交任务线程+线程数
		this.executor = new ThreadPoolExecutor(nThreads + 1, nThreads + 1, 60, TimeUnit.SECONDS,
				new LinkedBlockingQueue<>(), factory);
		// 必须用 execute 而非 submit：submit 把任务包成 FutureTask，shutdownNow 返回的
		// 未启动任务列表里是包装对象而非 ExecutingRunnable，无法 markDone，
		// shutdown() 会永久等一个永不完成的队头（失败率停批死锁根因）。
		this.executor.execute(this);
	}

	public static ThreadPool create(int nThreads) {
		return new ThreadPool(nThreads);
	}

	public static ThreadPool create(int nThreads, int queueCapacity) {
		return new ThreadPool(nThreads, queueCapacity);
	}

	public void submit(Runnable runnable) {
		if (!running || stoppedNow) {
			return; // 已停止：丢弃，不再排队执行
		}
		ExecutingRunnable executingRunnable = new ExecutingRunnable(runnable);
		try {
			executingQueue.put(executingRunnable);
			// 有界队列满时背压等待，但必须周期性感知 shutdownNow：提交线程通常不是
			// 池线程、不会被 shutdownNow 中断，put 死等会与停批竞态挂住提交方，
			// 且任务登记在 executingQueue 后无人 markDone，shutdown() 永久等待。
			while (!threadQueue.offer(executingRunnable, 50, TimeUnit.MILLISECONDS)) {
				if (stoppedNow) {
					executingRunnable.markDone();
					return;
				}
			}
			// 入队与 shutdownNow 排空竞态：排空已结束、调度线程已退出时任务只剩自己撤销；
			// 若调度线程先取走，它会按 stoppedNow 标记完成，二者必居其一。
			if (stoppedNow && threadQueue.remove(executingRunnable)) {
				executingRunnable.markDone();
			}
		} catch (InterruptedException e) {
			// 提交线程被取消：恢复中断标记并撤销已登记任务，不能吞掉后继续跑
			threadQueue.remove(executingRunnable);
			executingRunnable.markDone();
			Thread.currentThread().interrupt();
		}
	}

	/** 等全部已提交任务完成（不 spin、不吞中断：等待线程被中断则转 shutdownNow） */
	public void shutdown() {
		while (true) {
			ExecutingRunnable head = executingQueue.peek();
			if (head == null) {
				break;
			}
			if (!head.isExecuting()) {
				executingQueue.remove(head);
				continue;
			}
			try {
				Thread.sleep(10);
			} catch (InterruptedException e) {
				shutdownNow();
				Thread.currentThread().interrupt();
				return;
			}
		}
		running = false;
		this.executor.shutdown();
		while (!this.executor.isTerminated()) {
			try {
				this.executor.awaitTermination(50, TimeUnit.MILLISECONDS);
			} catch (InterruptedException e) {
				shutdownNow();
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	/**
	 * 真停：丢弃排队任务 + interrupt 执行/调度线程。幂等，可重复调用：
	 * 每次都重新排空两级队列并标记完成，覆盖与 submit/dispatch 的竞态窗口
	 * （任务可能在首次排空之后才被提交方入队或被调度线程分发到 executor）。
	 * 所有已登记任务必经以下之一 markDone：threadQueue 排空、executor 未启动
	 * 列表（execute 未包装，列表里就是 ExecutingRunnable 本身）、运行中任务的
	 * finally、submit 的停批自撤销、调度线程退出前排空。shutdown() 因此不会挂死。
	 */
	public void shutdownNow() {
		stoppedNow = true;
		running = false;
		ExecutingRunnable queued;
		while ((queued = threadQueue.poll()) != null) {
			queued.markDone();
		}
		List<Runnable> neverStarted = this.executor.shutdownNow();
		for (Runnable runnable : neverStarted) {
			if (runnable instanceof ExecutingRunnable executing) {
				executing.markDone();
			}
		}
		// executor.shutdownNow 之后调度线程可能刚把任务分发进来被拒（其 catch 里
		// markDone），或提交方刚入队（其停批自撤销）；再排空一次兜底。
		while ((queued = threadQueue.poll()) != null) {
			queued.markDone();
		}
	}

	public boolean isStoppedNow() {
		return stoppedNow;
	}

	@Override
	public void run() {
		try {
			while (running) {
				ExecutingRunnable runnable = threadQueue.poll(100, TimeUnit.MILLISECONDS);
				if (runnable != null) {
					if (!running || stoppedNow) {
						runnable.markDone();
					} else {
						try {
							// execute 而非 submit，理由见构造器：未启动任务须能被
							// shutdownNow 识别并 markDone
							executor.execute(runnable);
						} catch (java.util.concurrent.RejectedExecutionException e) {
							runnable.markDone();
						}
					}
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		// 退出前把残留排队任务标记完成，避免 shutdown() 等待者挂死
		ExecutingRunnable queued;
		while ((queued = threadQueue.poll()) != null) {
			queued.markDone();
		}
	}

	class ExecutingRunnable implements Runnable {

		private volatile boolean executing = true;
		private final Runnable runnable;

		ExecutingRunnable(Runnable runnable) {
			this.runnable = runnable;
		}

		public boolean isExecuting() {
			return executing;
		}

		void markDone() {
			this.executing = false;
		}

		@Override
		public void run() {
			try {
				if (!stoppedNow) {
					runnable.run();
				}
			} finally {
				this.executing = false;
			}
		}
	}
}
