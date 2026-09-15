public class Sprint extends Module {
    private int enables;

    Sprint() {
        super("Sprint");
    }

    @Override
    protected void onEnable() {
        enables++;
    }

    int enables() {
        return enables;
    }
}
