public class Main {
    static String bar(int filled, int total) {
        int shown = Math.max(0, Math.min(total, filled));
        StringBuilder sb = new StringBuilder(total + 2).append('[');
        for (int i = 0; i < total; i++) sb.append(i < shown ? '#' : '-');
        return sb.append(']').toString();
    }

    public static void main(String[] args) {
        System.out.println(bar(3, 5));
    }
}
