package mixed;

/** A mixin adds it to Inventory. */
public interface Backpack {
    int mixed$count();

    void mixed$add(String item);

    default String mixed$name() { return "backpack" + Mixed.VERSION; }
}
