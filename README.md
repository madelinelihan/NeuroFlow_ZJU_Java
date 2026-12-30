NeuroFlow：分布式AI训练图优化引擎
1. 故事背景：
在近未来，AI模型训练变得极其庞大，计算图（Computational Graph）包含数百万个节点（操作）和边（张量依赖）。训练一次模型需要数周时间，而你的任务是为AI训练中心开发一个高性能的计算图优化与执行引擎，名为 NeuroFlow。

AI研究员们提交的计算图常常存在冗余、并行度低、内存访问冲突等问题。NeuroFlow需要：

自动分析计算图结构（DAG）；

识别可并行节点（无依赖或依赖已满足）；

使用线程池并发执行节点任务；

通过Future机制异步获取结果；

利用volatile确保共享状态可见性；

优化执行顺序以减少内存峰值（图优化）；

最终输出执行时间、并行度、内存使用等指标。

2. 核心目标：
实现一个多线程计算图执行引擎，支持：

图的构建与解析（节点 = 计算任务，边 = 数据依赖）

并发安全地执行无依赖节点

使用线程池管理任务

使用Future获取异步结果

使用volatile确保关键状态可见

实现至少一种图优化策略（如：内存预分配、节点融合、拓扑排序优化）

输出性能分析报告

3. 技术要求：
模块	要求
1. 计算图建模	使用类表示计算图（ComputationalGraph），节点为Node，边为依赖关系。每个节点有：ID、计算任务（如矩阵乘法、激活函数等模拟）、依赖列表、输出数据（用Future<double[]>表示）。
2. 节点并发执行	使用ExecutorService（如ThreadPoolExecutor）并发执行入度为0的节点。执行后减少依赖节点的入度，若新入度为0则提交执行。
3. Future与异步结果	每个节点的输出通过Future<double[]>传递，下游节点通过Future.get()获取输入数据（模拟张量）。
4. volatile共享状态	使用volatile变量记录：当前活跃线程数、已完成节点数、内存使用峰值（模拟）等，供监控线程实时读取。
5. 图优化策略（至少一种）	实现以下至少一种优化：① 拓扑排序优化：优先执行“释放内存多”的节点（如大输出张量被多个节点依赖）；② 节点融合：将连续的无分支小操作合并为一个节点（如“加法+ReLU”合并）；③ 内存预分配：根据图结构预分配输出缓冲区，减少动态分配。
6. 性能监控与输出	输出：- 总执行时间- 最大并发线程数- 平均线程利用率- 内存使用峰值（模拟）- 优化前后对比（若实现优化）
4. 功能模块
1). 图加载与验证（GraphLoader）
输入：*.json 标准 DAG 描述文件

检查：

节点 ID 唯一

边指向的节点存在

无环（抛出 CycleDetectedException）

解析库可以使用提供的Gson，也可以自行使用其他JSON库实现解析，但需要在实验报告中注明所用库及版本

2). 节点任务封装（NodeTaskFactory）
输入：一个 Node 对象 + 上游 Future<double[]>[]

动作：生成 Callable<double[]> 实现类 NodeTask

计算：调用 官方提供的 TaskSimulator.*(...) 方法，禁止自行写 sleep 或随机数

3). 并发执行引擎（GraphExecutor）
输入：ComputationalGraph + ExecutorService（固定 4 线程）

算法：动态拓扑调度：入度=0 立即 submit；任务完成回调减入度，新入度=0 继续 submit

数据结构：ConcurrentHashMap<String,Integer> inDegree + CountDownLatch（用于主线程等待）

并发安全：所有共享写操作必须无锁或基于 java.util.concurrent 原语

输出：当且仅当所有节点完成时返回；返回 Map<String,Future<double[]>> 供下游查询

4). 监控与指标（PerformanceMonitor）
共享变量：volatile int activeThreads、volatile int finishedNodes、volatile int peakMemoryMB

采样周期：每 10 ms 一次，禁止加锁

监控线程：单独的 Thread 循环采样，不干预业务线程

输出：在控制台实时打印：

[time=0231ms] active=3 finished=12 peakMem=128MB
结束条件：当 finishedNodes == totalNodes 时停止并生成 report.json

验收：采样日志中必须出现至少一次 active=4；peakMem 与 -Xmx 无关，仅统计已分配数组大小

5). 图优化引擎（OptimizationEngine）【必做 1 种】
实现以下至少一种优化：

拓扑排序优化：优先执行“释放内存多”的节点（如大输出张量被多个节点依赖）

节点融合：将连续的无分支小操作合并为一个节点（如“加法+ReLU”合并）

内存预分配：根据图结构预分配输出缓冲区，减少动态分配

6). 结果持久化（ResultWriter）
输出文件：results/<graph_id>_<timestamp>.json

内容：节点执行顺序、起止时间、总耗时、并行度曲线

格式：参考 results/sample_report.json

7). 启动与命令行接口（Main CLI）
启动参数：

java -jar NeuroFlow.jar --graph <file> --reportDir <dir>
交互命令：status 实时打印监控快照；exit 优雅关闭并写报告

错误处理：任何异常打印 ERROR: <msg> 并以非 0 退出码结束

验收：脚本自动跑 3 个图，全程无人工干预，退出码=0 且生成全部文件即通过

5. 可选扩展（加分项）：
可视化输出：生成DOT格式文件，用Graphviz可视化执行顺序

容错机制：某个节点失败时，重试或跳过并记录

真实计算负载：使用ND4J或Java矩阵库进行真实矩阵运算

多轮执行对比：支持A/B测试：优化前后执行同一图多次，统计性能

优化代码结构：使用现代Java特性（如记录类、CompletableFuture等）提升代码可读性和性能

6. 提交内容：
提交2个文件：

实验报告 PDF

包含以下内容的 ZIP 压缩包：

src/ 目录：完整源码，包含所有模块

README.md：说明如何编译、运行、测试

results/ 目录：包含所有测试图的输出报告

NeuroFlow.jar：可执行JAR包

ZIP 内可自由添加其他辅助文件，但必须包含上述内容。
