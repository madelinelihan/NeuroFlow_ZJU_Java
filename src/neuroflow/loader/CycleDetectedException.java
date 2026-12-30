package neuroflow.loader;

public final class CycleDetectedException extends IllegalArgumentException {
    public CycleDetectedException(String graphId) {
        super("Cycle detected in graph " + graphId);
    }
}
