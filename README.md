# NeuroFlow：分布式 AI 训练图优化引擎

## 1. 故事背景

在近未来，AI 模型训练变得极其庞大，计算图（Computational Graph）包含数百万个节点（操作）和边（张量依赖）。训练一次模型需要数周时间，而你的任务是为 AI 训练中心开发一个高性能的计算图优化与执行引擎，名为 **NeuroFlow**。

AI 研究员们提交的计算图常常存在冗余、并行度低、内存访问冲突等问题。NeuroFlow 需要完成以下工作。

- 自动分析计算图结构（DAG）
- 识别可并行节点（无依赖或依赖已满足）
- 使用线程池并发执行节点任务
- 通过 `Future` 机制异步获取结果
- 利用 `volatile` 确保共享状态可见性
- 优化执行顺序以减少内存峰值（图优化）
- 最终输出执行时间、并行度、内存使用等指标

## 2. 核心目标

实现一个多线程计算图执行引擎，支持以下功能。

- 图的构建与解析（节点 = 计算任务，边 = 数据依赖）
- 并发安全地执行无依赖节点
- 使用线程池管理任务
- 使用 `Future` 获取异步结果
- 使用 `volatile` 确保关键状态可见
- 实现至少一种图优化策略（如内存预分配、节点融合、拓扑排序优化）
- 输出性能分析报告

## 3. 技术要求

| 模块 | 要求 |
| --- | --- |
| 1. 计算图建模 | 使用类表示计算图（`ComputationalGraph`），节点为 `Node`，边为依赖关系。每个节点有 ID、计算任务（如矩阵乘法、激活函数等模拟）、依赖列表、输出数据（用 `Future<double[]>` 表示）。 |
| 2. 节点并发执行 | 使用 `ExecutorService`（如 `ThreadPoolExecutor`）并发执行入度为 0 的节点。执行后减少依赖节点的入度，若新入度为 0 则提交执行。 |
| 3. `Future` 与异步结果 | 每个节点的输出通过 `Future<double[]>` 传递，下游节点通过 `Future.get()` 获取输入数据（模拟张量）。 |
| 4. `volatile` 共享状态 | 使用 `volatile` 变量记录当前活跃线程数、已完成节点数、内存使用峰值（模拟）等，供监控线程实时读取。 |
| 5. 图优化策略（至少一种） | ① **拓扑排序优化**　优先执行“释放内存多”的节点（如大输出张量被多个节点依赖）。<br>② **节点融合**　将连续的无分支小操作合并为一个节点（如“加法 + ReLU”合并）。<br>③ **内存预分配**　根据图结构预分配输出缓冲区，减少动态分配。 |
| 6. 性能监控与输出 | 输出总执行时间、最大并发线程数、平均线程利用率、内存使用峰值（模拟）、优化前后对比（若实现优化）。 |

## 4. 功能模块

### 4.1 图加载与验证（`GraphLoader`）

**输入**　`*.json` 标准 DAG 描述文件

**检查项**

- 节点 ID 唯一
- 边指向的节点存在
- 无环（检测到环时抛出 `CycleDetectedException`）

解析库可以使用提供的 Gson，也可以自行使用其他 JSON 库实现解析，但需要在实验报告中**注明所用库及版本**。

### 4.2 节点任务封装（`NodeTaskFactory`）

- **输入**　一个 `Node` 对象 + 上游 `Future<double[]>[]`
- **动作**　生成 `Callable<double[]>` 实现类 `NodeTask`
- **计算**　调用[官方提供的 `TaskSimulator.*(...)` 方法](simulator/TaskSimulator.java)，**禁止自行写 `sleep` 或随机数**。

### 4.3 并发执行引擎（`GraphExecutor`）

- **输入**　`ComputationalGraph` + `ExecutorService`（固定 **4 线程**）
- **算法**　动态拓扑调度。入度为 0 时立即 `submit`。任务完成后，通过回调减少下游节点的入度，新入度为 0 时继续 `submit`。
- **数据结构**　`ConcurrentHashMap<String, Integer> inDegree` + `CountDownLatch`（用于主线程等待）
- **并发安全**　所有共享写操作必须无锁或基于 `java.util.concurrent` 原语。
- **输出**　当且仅当所有节点完成时返回 `Map<String, Future<double[]>>`，供下游查询。

### 4.4 监控与指标（`PerformanceMonitor`）

- **共享变量**　`volatile int activeThreads`、`volatile int finishedNodes`、`volatile int peakMemoryMB`
- **采样周期**　每 **10 ms** 一次，禁止加锁。
- **监控线程**　单独的 `Thread` 循环采样，不干预业务线程。
- **结束条件**　当 `finishedNodes == totalNodes` 时停止并生成 `report.json`。

**控制台实时输出示例**

```text
[time=0231ms] active=3 finished=12 peakMem=128MB
```

**验收要求**

- 采样日志中必须出现至少一次 `active=4`。
- `peakMem` 与 `-Xmx` 无关，仅统计已分配数组大小。

### 4.5 图优化引擎（`OptimizationEngine`）

**至少实现以下一种优化。**

1. **拓扑排序优化**　优先执行“释放内存多”的节点（如大输出张量被多个节点依赖）。
2. **节点融合**　将连续的无分支小操作合并为一个节点（如“加法 + ReLU”合并）。
3. **内存预分配**　根据图结构预分配输出缓冲区，减少动态分配。

### 4.6 结果持久化（`ResultWriter`）

- **输出文件**　`results/<graph_id>_<timestamp>.json`
- **内容**　节点执行顺序、起止时间、总耗时、并行度曲线
- **格式**　参考 [`results/sample_report.json`](results/sample_report.json)

### 4.7 启动与命令行接口（Main CLI）

**启动参数**

```bash
java -jar NeuroFlow.jar --graph <file> --reportDir <dir>
```

**交互命令**

- `status` 实时打印监控快照。
- `exit` 优雅关闭并写报告。

**错误处理**　任何异常打印 `ERROR: <msg>` 并以非 0 退出码结束。

**验收要求**　脚本自动跑 3 个图，全程无人工干预，退出码为 0 且生成全部文件即通过。

## 5. 可选扩展（加分项）

- **可视化输出**　生成 DOT 格式文件，用 Graphviz 可视化执行顺序。
- **容错机制**　某个节点失败时，重试或跳过并记录。
- **真实计算负载**　使用 ND4J 或 Java 矩阵库进行真实矩阵运算。
- **多轮执行对比**　支持 A/B 测试，优化前后执行同一图多次，统计性能。
- **优化代码结构**　使用现代 Java 特性（如记录类、`CompletableFuture` 等）提升代码可读性和性能。

## 6. 提交内容

提交 **2 个文件**。

1. **实验报告（PDF）**
2. **ZIP 压缩包**，必须包含以下内容。

   | 文件或目录 | 内容 |
   | --- | --- |
   | `src/` | 完整源码，包含所有模块 |
   | `README.md` | 说明如何编译、运行、测试 |
   | `results/` | 包含所有测试图的输出报告 |
   | `NeuroFlow.jar` | 可执行 JAR 包 |

ZIP 内可自由添加其他辅助文件，但必须包含上述内容。

---

## 本地运行与测试

在项目根目录打开 PowerShell，使用 JDK 17 或更高版本。各阶段的脚本都会先编译再运行，使用仓库内的 Gson 2.13.2。

### 第一、二阶段 · 读图和节点任务

```powershell
# 第一阶段：查看节点依赖与初始入度
.\run-demo.bat graph_simple.json

# 第二阶段：在线程池中执行 A、B/C、D，观察每个节点的输入和输出长度
.\run-task-demo.bat

# 先运行第二阶段脚本，再验证四张图的节点计算及异常处理
java -cp "out;gson-2.13.2.jar" tests/NodeTaskTest.java
```

[第二阶段演示](src/neuroflow/demo/NodeTaskDemo.java) 手动安排提交顺序。B 和 C 共享 A 的 `Future`，D 通过两个 `Future` 取得 B 和 C 的结果。四个节点的输出都应为 `double[16384]`。

### 第三阶段 · 动态拓扑调度

```powershell
# 默认运行 graph_simple.json，也可以传入其他 DAG 文件
.\run-executor-demo.bat
.\run-executor-demo.bat graph_complex.json
.\run-executor-demo.bat graph_high_parallel.json

# 运行任一第三阶段演示后，执行调度测试
java -cp "out;gson-2.13.2.jar" tests/GraphExecutorTest.java
```

[第三阶段演示](src/neuroflow/demo/GraphExecutorDemo.java) 创建固定 4 线程的线程池，把整张图交给 [GraphExecutor](src/neuroflow/executor/GraphExecutor.java)。工作线程记录节点完成时的时间和线程名，主线程在执行结束后打印记录。独立节点的完成顺序可以随运行变化。

用 `graph_complex.json` 观察分支之间的依赖。A 完成后，B、C、D 都能运行。只要 D 完成，F 就可以提交。E 需要同时等到 B 和 C 完成。最后 G 等待 E 和 F。

1. 每轮执行都新建入度表和节点的 `CompletableFuture<double[]>`。首批任务只按**初始入度**筛选。
2. 节点成功完成后，回调通过 `inDegree.merge(id, -1, Integer::sum)` 原子地更新下游的**剩余入度**。只有得到 0 的线程提交该下游节点。
3. `pending` 统计尚未结束的工作，初始值 1 代表首批任务的提交过程。每个回调先登记新任务，再减去自己。计数归零时，`CountDownLatch` 唤醒主线程。执行器检查所有节点的结果后才返回。

[调度测试](tests/GraphExecutorTest.java) 检查四张图的依赖顺序和提交次数，并覆盖独立分支、重复执行、调用方中断、非法任务、环和线程池拒绝提交。

### 第四阶段 · 性能监控

```powershell
# 默认运行 graph_high_parallel.json，观察 active=4
.\run-monitor-demo.bat

# 指定其他图，每次成功执行都会更新项目根目录的 report.json
.\run-monitor-demo.bat graph_complex.json
Get-Content .\report.json -Raw

# 运行过监控演示后，验证报告字段、并发数、计时和数组字节数
java -cp "out;gson-2.13.2.jar" tests/PerformanceMonitorTest.java
```

[监控演示](src/neuroflow/demo/PerformanceMonitorDemo.java) 为每次执行创建一个 [PerformanceMonitor](src/neuroflow/monitor/PerformanceMonitor.java)。工作线程在 `NodeTask.call()` 前后更新计数。独立监控线程以 10 ms 为目标间隔，按实际采样时刻打印日志并记录曲线。系统调度和控制台输出可能使间隔略有变化。最后一个节点完成时立即唤醒监控线程，记录 `active=0` 和最终完成数。

| 指标 | 统计方法 |
| --- | --- |
| 总执行时间 | 从监控启动到执行器完成，包含调度时间，排除 JSON 读写和等待采样线程退出的时间。 |
| 最大并发数 | 每次工作线程进入计算时更新最大值，短于采样周期的任务也会计入。 |
| 平均线程利用率 | 所有节点的 `call()` 耗时之和除以（总耗时 × 4）。使用纳秒计算，表示工作线程占用率。 |
| 模拟内存峰值 | 本阶段所有输出都保存在 `Future` 中。每个返回数组按 `length × Double.BYTES` 累计，最后除以 1,048,576 向下取整。控制台摘要另列精确字节数。 |

[报告](src/neuroflow/report/PerformanceReport.java) 沿用 [样例](results/sample_report.json) 的字段。节点按开始时间排列，`output_size` 为数组元素个数，曲线的 `timestamp_ms` 为相对本轮起点的毫秒数。简单图的 4 个输出共 524,288 字节，所以 `peak_memory_mb` 为 0。高并行图的 5 个输出共 2,621,440 字节，记录为 2 MB。

本阶段在 `results/` 中保留了四份优化前的实测报告。下表展示各图单次运行的结果，耗时和利用率会随运行环境变化。

| 图与报告 | 总耗时 | 最大并发数 | 平均线程利用率 | 输出数组总量 |
| --- | ---: | ---: | ---: | ---: |
| [简单分支](results/simple_parallel_1798607853650.json) | 228 ms | 2 | 27.11% | 0.5 MiB |
| [串行链](results/linear_chain_1798607854661.json) | 493 ms | 1 | 22.43% | 10 MiB |
| [多层依赖](results/complex_dag_1798607856036.json) | 338 ms | 3 | 33.45% | 3.5 MiB |
| [高并行](results/high_parallel_1798607857072.json) | 255 ms | 4 | 67.01% | 2.5 MiB |

### 第五阶段 · 拓扑排序优化

```powershell
# 默认使用额外的内存压力测试图，也可以指定任一官方图
.\run-optimization-demo.bat
.\run-optimization-demo.bat graph_complex.json

# 每次成功运行会更新 comparison.json。运行过演示后可单独执行测试
Get-Content .\comparison.json -Raw
java -cp "out;gson-2.13.2.jar" tests/OptimizationEngineTest.java
```

[OptimizationEngine](src/neuroflow/optimization/OptimizationEngine.java) 实现第 4.5 节的第一种策略。两种模式都由执行器在入度归零时提交节点，使用同一个固定四线程池。原有的 `new GraphExecutor(pool)` 默认使用 `FIFO`。使用 `new GraphExecutor(pool, Strategy.RELEASE_FIRST)` 可开启优化。

- **FIFO**　线程池按提交顺序处理等待任务。
- **RELEASE_FIRST**　按上游输出大小估算每个就绪节点的优先级。对每个上游，用其输出字节数除以直接消费者数，再把各项相加。分值高的先执行，同分按入队序号排序。若两个节点共用 2 MiB 输入，它们各得到 1 MiB 的优先级权重。
- **任务派发**　`Semaphore.tryAcquire()` 将已派发任务限制在 4 个。其余就绪任务留在 `PriorityBlockingQueue` 中，新就绪的高优先级任务可以排到前面。正在运行的任务不会被抢占。

#### 如何读对比报告

- `output_bytes` 统计所有输出数组的字节数，与第四阶段口径一致。实验要求保留所有节点的 `Future` 供查询，改变调度顺序不会减少这项数值。
- `peak_live_bytes` 是**模拟活跃张量峰值**。[TensorLiveness](src/neuroflow/optimization/TensorLiveness.java) 按 `completion_order` 回放每次计算，先加入当前节点的输出并记录峰值，再扣除最后一个消费者已完成的输入。最终输出保留到图执行结束。共享输入只扣一次，优先级权重不参与统计。
- `live_peak_reduction_percent` 按两组平均活跃峰值计算。这个指标反映中间结果的生存期，不能用来推断 JVM 实际堆内存下降了多少。

[对比演示](src/neuroflow/demo/OptimizationDemo.java) 对每种策略各预热一次，再执行 4 组配对测试，交替先后顺序。两组都开启监控，控制台只显示每组摘要。下表为本次实验的均值，单位 MiB 按 1,048,576 字节换算。

| 测试图与实测报告 | FIFO 耗时 | 优化耗时 | FIFO 活跃峰值 | 优化活跃峰值 | 峰值降幅 |
| --- | ---: | ---: | ---: | ---: | ---: |
| [简单分支](results/optimization/simple_parallel.json) | 189.50 ms | 190.00 ms | 0.375 MiB | 0.375 MiB | 0% |
| [串行链](results/optimization/linear_chain.json) | 423.50 ms | 421.50 ms | 4 MiB | 4 MiB | 0% |
| [多层依赖](results/optimization/complex_dag.json) | 258.00 ms | 260.25 ms | 2 MiB | 2 MiB | 0% |
| [高并行](results/optimization/high_parallel.json) | 197.50 ms | 197.25 ms | 2.5 MiB | 2.5 MiB | 0% |
| [额外内存压力图](results/optimization/memory_pressure.json) | 153.00 ms | 154.50 ms | 24.000 MiB | 8.004 MiB | 66.65% |

四张官方图最多有 4 个并行节点，就绪队列中可重排的任务很少。[额外测试图](graph_memory.json) 包含 12 条独立的 `P → C` 分支和一个汇合节点 `Z`。每个 P 产生 2 MiB 输出，C 只产生 512 字节。优先执行 C 能缩短大数组的逻辑生存期。本次两组都生成了 25,172,480 字节输出，优化组平均耗时增加 1.50 ms。
