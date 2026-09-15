public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("spending with enough mana", () -> {
            Mana m = new Mana(10);
            Harness.expect("new Mana(10).spend(4)", true, m.spend(4));
            Harness.expect("current() after spending 4 of 10", 6, m.current());
            Harness.expect("spend(6) with 6 left", true, m.spend(6));
            Harness.expect("current() after spending the rest", 0, m.current());
        });
        Harness.check("not enough mana", () -> {
            Mana m = new Mana(3);
            Harness.expect("new Mana(3).spend(5)", false, m.spend(5));
            Harness.expect("current() after a refused spend", 3, m.current());
        });
        Harness.finish();
    }
}
