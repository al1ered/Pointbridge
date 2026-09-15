public class CallbackInfo {
    private boolean cancelled;
    private Object returnValue;

    public void cancel() {
        cancelled = true;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    public void setReturnValue(Object value) {
        returnValue = value;
    }

    public Object getReturnValue() {
        return returnValue;
    }
}
