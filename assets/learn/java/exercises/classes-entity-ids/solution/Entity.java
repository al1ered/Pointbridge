public class Entity {
    static int nextId = 1;

    final int id;

    Entity() {
        id = nextId++;
    }
}
