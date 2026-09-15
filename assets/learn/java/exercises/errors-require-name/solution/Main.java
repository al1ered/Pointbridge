class ModuleException extends RuntimeException {
    ModuleException(String message) {
        super(message);
    }
}

public class Main {
    static void requireName(String name) {
        if (name == null || name.isBlank()) throw new ModuleException("module name is missing");
    }
}
