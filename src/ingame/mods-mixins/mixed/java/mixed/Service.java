package mixed;

public interface Service {
    String FOUND = java.util.ServiceLoader.load(Service.class).findFirst().orElseThrow().name();

    String name();
}
