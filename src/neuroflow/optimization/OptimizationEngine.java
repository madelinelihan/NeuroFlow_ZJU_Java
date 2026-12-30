package neuroflow.optimization;

import neuroflow.model.Node;

import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** 仅在已经满足全部依赖的节点之间选择执行顺序。每轮执行使用独立的就绪队列。 */
public final class OptimizationEngine {
    public enum Strategy { FIFO, RELEASE_FIRST }

    private record Ready(long priority, long sequence, Runnable task, Consumer<Throwable> reject) {}

    private final ExecutorService pool;
    private final Strategy strategy;
    private final Semaphore slots;
    private final AtomicLong sequence = new AtomicLong();
    private final PriorityBlockingQueue<Ready> ready = new PriorityBlockingQueue<>(11,
            Comparator.comparingLong(Ready::priority).reversed().thenComparingLong(Ready::sequence));

    public OptimizationEngine(ExecutorService pool, int parallelism, Strategy strategy) {
        if (parallelism <= 0) {
            throw new IllegalArgumentException("Invalid parallelism");
        }
        this.pool = Objects.requireNonNull(pool);
        this.strategy = Objects.requireNonNull(strategy);
        this.slots = new Semaphore(parallelism);
    }

    /** 共享输入的释放收益由它的所有消费者分摊。此值只用于排序，不用于统计内存。 */
    public static long releasePriority(Node node) {
        long bytes = 0;
        for (Node parent : node.getDependencies()) {
            int[] dims = parent.getOutputDims();
            long size = (long) dims[0] * dims[1] * Double.BYTES;
            bytes += size / parent.getSuccessors().size();
        }
        return bytes;
    }

    public void submit(Node node, Runnable task, Consumer<Throwable> reject) {
        if (strategy == Strategy.FIFO) {
            pool.submit(task);
            return;
        }
        ready.add(new Ready(releasePriority(node), sequence.getAndIncrement(), task, reject));
        dispatch();
    }

    private void dispatch() {
        // 不把所有任务提前塞进线程池的 FIFO 队列。没有空位时立即返回，不阻塞工作线程。
        while (!ready.isEmpty() && slots.tryAcquire()) {
            Ready next = ready.poll();
            if (next == null) {
                slots.release(); // 其他线程可能已取走最后一个节点。
                continue;
            }
            try {
                pool.submit(() -> {
                    try {
                        next.task().run();
                    } finally {
                        slots.release();
                        dispatch();
                    }
                });
            } catch (RuntimeException | Error error) {
                slots.release();
                // 当前派发的可能是另一个线程入队的任务，必须通知该任务自己的 Future。
                next.reject().accept(error);
            }
        }
    }
}
