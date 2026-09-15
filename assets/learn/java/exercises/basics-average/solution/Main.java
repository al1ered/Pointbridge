public class Main {
    static double average(int... values) {
        if (values.length == 0) return 0.0;
        long sum = 0;
        for (int v : values) sum += v;
        return (double) sum / values.length;
    }

    public static void main(String[] args) {
        System.out.println(average(1, 2));
    }
}
