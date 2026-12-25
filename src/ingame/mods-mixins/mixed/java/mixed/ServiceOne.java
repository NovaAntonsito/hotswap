package mixed;

public class ServiceOne implements Service {
    @Override
    public String name() { return "service" + Mixed.VERSION; }
}
