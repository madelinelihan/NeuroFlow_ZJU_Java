package neuroflow.monitor;

import neuroflow.model.ComputationalGraph;
import neuroflow.optimization.TensorLiveness;
import neuroflow.report.PerformanceReport;
import neuroflow.report.PerformanceReport.EarlyExit;
import neuroflow.report.PerformanceReport.Metrics;
import neuroflow.report.PerformanceReport.NodeExecution;
import neuroflow.report.PerformanceReport.Sample;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/** 每轮执行使用一个监控器。工作线程更新计数，独立采样线程记录曲线。 */
public final class PerformanceMonitor {
    private static final long PERIOD_NS = TimeUnit.MILLISECONDS.toNanos(10);
    private static final long BYTES_PER_MB = 1024L * 1024;

    // volatile 保证读线程可见。多个工作线程同时加减时，使用原子更新器避免丢失更新。
    private volatile int activeThreads;
    private volatile int finishedNodes;
    private volatile int peakMemoryMB;
    private static final AtomicIntegerFieldUpdater<PerformanceMonitor> ACTIVE =
            AtomicIntegerFieldUpdater.newUpdater(PerformanceMonitor.class, "activeThreads");
    private static final AtomicIntegerFieldUpdater<PerformanceMonitor> FINISHED =
            AtomicIntegerFieldUpdater.newUpdater(PerformanceMonitor.class, "finishedNodes");
    private static final AtomicIntegerFieldUpdater<PerformanceMonitor> PEAK_MB =
            AtomicIntegerFieldUpdater.newUpdater(PerformanceMonitor.class, "peakMemoryMB");

    private final AtomicInteger maxConcurrency = new AtomicInteger();
    private final AtomicLong busyNanos = new AtomicLong();
    private final AtomicLong outputBytes = new AtomicLong();
    // 并行任务可能在同一毫秒启动。保留纳秒时间排序，最终报告沿用课程的毫秒单位。
    private record TimedExecution(long startNanos, NodeExecution event) {}
    private final ConcurrentLinkedQueue<TimedExecution> executions = new ConcurrentLinkedQueue<>();
    private final List<Sample> curve = new ArrayList<>(); // 只有采样线程写入，主线程 join 后读取
    private final StringBuilder line = new StringBuilder(64);
    private final Thread sampler = new Thread(this::sampleLoop, "neuroflow-monitor");
    private final PrintStream log;

    private ComputationalGraph graph;
    private String graphId;
    private long peakLiveBytes;
    private int totalNodes;
    private int poolSize;
    private long startTimeMs;
    private volatile long startNanos;
    private long elapsedNanos;
    private volatile boolean stopped;

    public PerformanceMonitor() {
        this(System.out);
    }

    public PerformanceMonitor(PrintStream log) {
        this.log = Objects.requireNonNull(log);
    }

    public void start(ComputationalGraph graph, int poolSize) {
        if (sampler.getState() != Thread.State.NEW) {
            throw new IllegalStateException("Use a new monitor for each run");
        }
        if (poolSize <= 0) {
            throw new IllegalArgumentException("Invalid pool size");
        }
        this.graph = graph;
        this.graphId = graph.getGraphId();
        this.totalNodes = graph.getNodes().size();
        this.poolSize = poolSize;
        startTimeMs = System.currentTimeMillis();
        startNanos = System.nanoTime();
        sampler.start();
    }

    /** 只统计工作线程执行 call() 的时间，不把排队和下游调度算进去。 */
    public double[] measure(String nodeId, Callable<double[]> task) throws Exception {
        int active = ACTIVE.incrementAndGet(this);
        maxConcurrency.accumulateAndGet(active, Math::max);
        long begin = System.nanoTime();
        double[] output;
        long end;
        try {
            output = task.call();
        } finally {
            end = System.nanoTime();
            ACTIVE.decrementAndGet(this);
        }

        // Future 保留所有节点的输出。先按真实数组长度累计字节，再统一换算为整数 MB。
        long bytes = outputBytes.addAndGet((long) output.length * Double.BYTES);
        PEAK_MB.accumulateAndGet(this, (int) (bytes / BYTES_PER_MB), Math::max);
        busyNanos.addAndGet(end - begin);
        long startMs = startTimeMs + millis(begin - startNanos);
        long endMs = startTimeMs + millis(end - startNanos);
        NodeExecution event = new NodeExecution(nodeId, startMs, endMs, endMs - startMs, output.length);
        executions.add(new TimedExecution(begin, event));
        if (FINISHED.incrementAndGet(this) == totalNodes) {
            LockSupport.unpark(sampler); // 不必再多等一个采样周期
        }
        return output;
    }

    /** status 可在主线程刚启动时到达。它只读计数，不向 10 ms 采样曲线追加数据。 */
    public String snapshot() {
        long start = startNanos;
        long time = start == 0 ? 0 : millis(stopped ? elapsedNanos : System.nanoTime() - start);
        return formatLine(new StringBuilder(64), time, activeThreads, finishedNodes).toString();
    }

    private StringBuilder formatLine(StringBuilder buffer, long time, int active, int finished) {
        String stamp = Long.toString(time);
        buffer.setLength(0);
        return buffer.append("[time=").append("0000", 0, Math.max(0, 4 - stamp.length()))
                .append(stamp).append("ms] active=").append(active)
                .append(" finished=").append(finished).append(" peakMem=").append(peakMemoryMB)
                .append("MB");
    }

    private void sampleLoop() {
        long next = startNanos;
        while (true) {
            long now = System.nanoTime();
            boolean stop = stopped;
            int finished = finishedNodes;
            if (!stop && finished < totalNodes && now < next) {
                LockSupport.parkNanos(next - now);
                continue;
            }

            long time = millis(stop ? elapsedNanos : now - startNanos);
            int active = activeThreads;
            curve.add(new Sample(time, active, finished));
            // 复用采样线程独占的缓冲区，避免首次 printf 初始化占用采样周期。
            log.println(formatLine(line, time, active, finished));
            if (stop || finished == totalNodes) {
                return;
            }
            // 用固定时间轴计算下一次采样。控制台偶尔变慢时跳过错过的时刻，不补造样本。
            long late = System.nanoTime() - next;
            next += (late / PERIOD_NS + 1) * PERIOD_NS;
        }
    }

    /** 执行失败或调用方中断时，finishedNodes 可能永远达不到 totalNodes。 */
    public void stop() throws InterruptedException {
        elapsedNanos = System.nanoTime() - startNanos;
        stopped = true;
        LockSupport.unpark(sampler);
        try {
            sampler.join();
            if (graph != null && activeThreads == 0) {
                // 在计时结束后按完成顺序回放一次。开始顺序无法反映共享输入何时被用完。
                Iterable<NodeExecution> events = () -> executions.stream().map(TimedExecution::event).iterator();
                peakLiveBytes = TensorLiveness.peakBytes(graph, events);
            }
        } finally {
            // 报告只需数值，避免监控器继续通过图持有所有 Future 和输出数组。
            graph = null;
        }
    }

    public long getPeakMemoryBytes() {
        return outputBytes.get();
    }

    private void requireComplete() {
        if (!stopped || sampler.isAlive() || finishedNodes != totalNodes) {
            throw new IllegalStateException("Graph execution is incomplete");
        }
    }

    /** 保留工作线程登记输出的先后次序，同一毫秒内完成的节点也有确定的顺序。 */
    public List<NodeExecution> completionOrder() {
        requireComplete();
        return executions.stream().map(TimedExecution::event).toList();
    }

    public PerformanceReport report() {
        requireComplete();
        return buildReport(null);
    }

    /** 仅在用户请求 exit 且所有工作线程已收尾后，允许导出部分结果。 */
    public PerformanceReport reportOnExit() {
        if (!stopped || sampler.isAlive() || activeThreads != 0) {
            throw new IllegalStateException("Graph execution has not stopped");
        }
        return buildReport(finishedNodes == totalNodes ? null : new EarlyExit(finishedNodes, totalNodes));
    }

    private PerformanceReport buildReport(EarlyExit earlyExit) {
        double utilization = elapsedNanos == 0 ? 0 : 100.0 * busyNanos.get() / elapsedNanos / poolSize;
        Metrics metrics = new Metrics(peakMemoryMB, outputBytes.get(), peakLiveBytes, maxConcurrency.get(),
                String.format(Locale.ROOT, "%.2f%%", utilization), List.copyOf(curve));
        List<NodeExecution> order = executions.stream().sorted(Comparator.comparingLong(TimedExecution::startNanos))
                .map(TimedExecution::event).toList();
        return new PerformanceReport(graphId, millis(elapsedNanos), order, metrics, earlyExit);
    }

    private static long millis(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }
}
