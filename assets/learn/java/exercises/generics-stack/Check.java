import java.util.NoSuchElementException;

public class Check {
    public static void main(String[] args) {
        Harness.check("push and pop", () -> {
            ArrayStack<String> s = new ArrayStack<>();
            s.push("a");
            s.push("b");
            s.push("c");
            Harness.expect("size() after 3 pushes", 3, s.size());
            Harness.expect("pop()", "c", s.pop());
            Harness.expect("pop()", "b", s.pop());
            Harness.expect("size() after 2 pops", 1, s.size());
        });
        Harness.check("peek doesn't remove", () -> {
            ArrayStack<Integer> s = new ArrayStack<>();
            s.push(5);
            Harness.expect("peek()", 5, s.peek());
            Harness.expect("size() after peek", 1, s.size());
            Harness.expect("isEmpty()", false, s.isEmpty());
        });
        Harness.check("grows past the start size", () -> {
            ArrayStack<Integer> s = new ArrayStack<>();
            for (int i = 0; i < 500; i++) s.push(i);
            Harness.expect("size() after 500 pushes", 500, s.size());
            Harness.expect("pop() after 500 pushes", 499, s.pop());
            for (int i = 498; i >= 0; i--) Harness.expect("pop() in order", i, s.pop());
            Harness.expect("isEmpty() after popping everything", true, s.isEmpty());
        });
        Harness.check("empty stack", () -> {
            ArrayStack<String> s = new ArrayStack<>();
            Harness.expectThrows("pop() on an empty stack", NoSuchElementException.class, s::pop);
            Harness.expectThrows("peek() on an empty stack", NoSuchElementException.class, s::peek);
        });
        Harness.finish();
    }
}
