import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
@interface Beta {
    String reason();
}

public class Main {
    static String betaReason(Class<?> type) {
        // TODO
        return "";
    }
}
