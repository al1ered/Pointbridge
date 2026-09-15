public class Check {
    public static void main(String[] args) {
        Harness.check("rgb parts", () -> {
            Color c = Color.rgb(12, 200, 255);
            Harness.expect("rgb(12, 200, 255).red()", 12, c.red());
            Harness.expect("rgb(12, 200, 255).green()", 200, c.green());
            Harness.expect("rgb(12, 200, 255).blue()", 255, c.blue());
        });
        Harness.check("rejects out of range parts", () -> {
            Harness.expectThrows("rgb(256, 0, 0)", IllegalArgumentException.class, () -> Color.rgb(256, 0, 0));
            Harness.expectThrows("rgb(0, -1, 0)", IllegalArgumentException.class, () -> Color.rgb(0, -1, 0));
        });
        Harness.check("hex round trip", () -> {
            Color c = Color.fromHex("#00ff41");
            Harness.expect("fromHex(\"#00ff41\").green()", 255, c.green());
            Harness.expect("fromHex(\"#00ff41\").blue()", 0x41, c.blue());
            Harness.expect("fromHex(\"#00ff41\").toHex()", "#00FF41", c.toHex());
            Harness.expect("rgb(10, 10, 10).toHex()", "#0A0A0A", Color.rgb(10, 10, 10).toHex());
        });
        Harness.check("rejects bad hex", () -> {
            Harness.expectThrows("fromHex(\"00ff41\")", IllegalArgumentException.class, () -> Color.fromHex("00ff41"));
            Harness.expectThrows("fromHex(\"#00ff4\")", IllegalArgumentException.class, () -> Color.fromHex("#00ff4"));
            Harness.expectThrows("fromHex(\"#zzzzzz\")", IllegalArgumentException.class, () -> Color.fromHex("#zzzzzz"));
        });
        Harness.check("constants", () -> {
            Harness.expect("BLACK.toHex()", "#000000", Color.BLACK.toHex());
            Harness.expect("WHITE.toHex()", "#FFFFFF", Color.WHITE.toHex());
        });
        Harness.finish();
    }
}
