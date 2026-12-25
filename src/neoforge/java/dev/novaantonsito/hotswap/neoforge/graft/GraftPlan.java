package dev.novaantonsito.hotswap.neoforge.graft;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Turns "the class with the mixins applied" into something a normal JVM accepts: the original class with the same methods and fields,
 * plus a companion class, loaded with the mod, that holds everything added.
 */
final class GraftPlan implements Opcodes {
    /** The mixins of a mod ask for something that only works at startup. */
    static final class UnsupportedMixinException extends Exception { UnsupportedMixinException(String message) { super(message); } }

    static final String LINKS = "dev/novaantonsito/hotswap/neoforge/graft/Links";
    static final String BSM = "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;";
    final String id;
    /** Untouched bytes of the classes of the mod, by internal name. */
    final Map<String, byte[]> modClasses;
    final Map<String, byte[]> define = new HashMap<>();
    final Map<String, byte[]> redefine = new LinkedHashMap<>();
    final Map<String, String> companions = new HashMap<>();
    /** Target -> original name+desc -> name in the companion. */
    final Map<String, Map<String, String>> methods = new HashMap<>();
    /** Interface -> classes of the game that get it. */
    final Map<String, Set<String>> addedInterfaces = new HashMap<>();
    final Map<String, Object[]> zeros = new HashMap<>();
    final List<String> warnings = new ArrayList<>();
    /** Anonymous classes of the mixins, and classes of the mixin package: the companion lives in another package and has to be able to use them. */
    final Set<String> generated = new HashSet<>(), opened = new HashSet<>();
    private final List<Target> targets = new ArrayList<>();
    private int n;

    GraftPlan(String id, Map<String, byte[]> modClasses) { this.id = id; this.modClasses = modClasses; }

    private static Handle bootstrap(String name, String rest) { return new Handle(H_INVOKESTATIC, LINKS, name, BSM + rest + ")Ljava/lang/invoke/CallSite;", false); }
    private static final Handle BRIDGE = bootstrap("bridge", "Ljava/lang/String;Ljava/lang/String;"), STATIC_FIELD = bootstrap("staticField", "Ljava/lang/String;Ljava/lang/String;"),
            MEMBER = bootstrap("member", "Ljava/lang/String;Ljava/lang/String;ILjava/lang/String;"), FIELD = bootstrap("addedField", "Ljava/lang/String;Ljava/lang/String;II"),
            INTERFACE = bootstrap("added", "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"), TYPE = bootstrap("cast", "Ljava/lang/String;Ljava/lang/String;");

    // --- one target ---
    final class Target {
        final String name; final ClassNode base, mixed; final ClassNode companion = new ClassNode();
        final Map<String, MethodNode> added = new LinkedHashMap<>();
        final Map<String, String> names = new HashMap<>();
        final Map<String, FieldNode> fields = new LinkedHashMap<>();
        final List<String> indexes = new ArrayList<>();
        boolean hasInitializer;
        Target(ClassNode base, ClassNode mixed) { this.base = base; this.mixed = mixed; this.name = base.name; }
    }

    private record Overriding(Target d, MethodNode m) {}
    private final List<Overriding> overrides = new ArrayList<>();
    /** Reads classes that get no mixins but whose method has to be detoured. */
    interface Reader { ClassNode read(String type) throws Exception; }
    Reader reader;
    /** owner.name+desc -> the original body, moved, so that super.x() does not enter the detour again. */
    private final Map<String, String[]> detours = new HashMap<>();

    /**
     * The JVM does not let T gain a method that overrides one of its parent S. Instead, the one of S first asks if the object is a T.
     */
    private void detour(Map<String, ClassNode> loose) throws UnsupportedMixinException {
        for (Overriding h : overrides) {
            String s = ClassTree.declaring(h.d.name, h.m.name, h.m.desc), k = s + "." + key(h.m);
            ClassNode c = null;
            for (Target o : targets) if (o.name.equals(s)) c = o.base;
            if (c == null) c = loose.get(s);
            if (c == null && !s.startsWith("java/")) try { loose.put(s, c = reader.read(s)); } catch (Exception e) { throw new UnsupportedMixinException("cannot read " + s); }
            if (s.startsWith("java/")) throw new UnsupportedMixinException("overrides " + h.m.name + " of Java in " + h.d.name);
            MethodNode b = c.methods.stream().filter(x -> key(x).equals(key(h.m))).findFirst().orElseThrow();
            if ((b.access & (ACC_ABSTRACT | ACC_NATIVE)) != 0) throw new UnsupportedMixinException("implements an abstract method: " + h.d.name + "." + h.m.name);
            Target stand = new Target(c, c);
            stand.companion.name = h.d.companion.name;
            if (moved.add(k)) {
                Target home = targets.stream().filter(o -> o.companion.name.equals(detours.get(k)[0])).findFirst().orElseThrow();
                pending.add(new Object[] {home, stand, copy(b), detours.get(k)[1]});
            }
            InsnList l = new InsnList();
            LabelNode no = new LabelNode();
            l.add(new VarInsnNode(ALOAD, 0)); l.add(new TypeInsnNode(INSTANCEOF, h.d.name)); l.add(new org.objectweb.asm.tree.JumpInsnNode(IFEQ, no));
            l.add(new VarInsnNode(ALOAD, 0)); l.add(new TypeInsnNode(CHECKCAST, h.d.name));
            int v = 1;
            for (Type a : Type.getArgumentTypes(h.m.desc)) { l.add(new VarInsnNode(a.getOpcode(ILOAD), v)); v += a.getSize(); }
            l.add(new InvokeDynamicInsnNode(h.d.names.get(key(h.m)), withThis(h.d.name, h.m.desc), BRIDGE, id, h.d.companion.name));
            l.add(new InsnNode(Type.getReturnType(h.m.desc).getOpcode(IRETURN)));
            l.add(no);
            b.instructions.insert(l);
            needFrames.add(s);
        }
    }
    private final List<Object[]> pending = new ArrayList<>();
    private final Set<String> needFrames = new HashSet<>();

    static String key(MethodNode m) { return m.name + m.desc; }

    /** First pass: what is added. The classes of the mod cannot load until every added interface is known. */
    void add(ClassNode base, ClassNode mixed) throws UnsupportedMixinException {
        Target d = new Target(base, mixed);
        d.companion.version = V21; d.companion.access = ACC_PUBLIC | ACC_SUPER; d.companion.superName = "java/lang/Object";
        d.companion.name = "hotswap/graft/" + id + "/" + d.name.replace('/', '_');
        Set<String> known = new HashSet<>();
        for (MethodNode m : base.methods) known.add(key(m));
        for (MethodNode m : mixed.methods) if (!known.contains(key(m))) {
            if (m.name.equals("<clinit>")) continue;
            if (m.name.equals("<init>")) throw new UnsupportedMixinException("new constructor in " + d.name);
            if ((m.access & (ACC_PRIVATE | ACC_STATIC)) == 0 && ClassTree.overrides(d.name, m.name, m.desc)) overrides.add(new Overriding(d, m));
            d.added.put(key(m), m);
            d.names.put(key(m), m.name.replaceAll("[^\\w$]", "_") + "$v" + n++);
        }
        Set<String> fields = new HashSet<>();
        for (FieldNode f : base.fields) fields.add(f.name + f.desc);
        List<Object> zeros = new ArrayList<>();
        for (FieldNode f : mixed.fields) if (!fields.contains(f.name + f.desc)) {
            d.fields.put(f.name + f.desc, f);
            if ((f.access & ACC_STATIC) != 0) {
                d.companion.fields.add(new FieldNode(ACC_PUBLIC | ACC_STATIC, f.name, f.desc, null, f.value));
            } else { d.indexes.add(f.name + f.desc); zeros.add(zero(f.desc)); }
        }
        this.zeros.put(d.name, zeros.toArray());
        for (String i : mixed.interfaces) if (!base.interfaces.contains(i)) {
            if (ClassTree.alreadyIs(d.name, i)) continue;
            if (!modClasses.containsKey(i)) throw new UnsupportedMixinException("adds a foreign interface: " + d.name + " implements " + i);
            addInterface(i, d);
        }
        companions.put(d.name, d.companion.name);
        methods.put(d.name, d.names);
        targets.add(d);
    }

    private void addInterface(String i, Target d) {
        addedInterfaces.computeIfAbsent(i, k -> new HashSet<>()).add(d.name);
        ClassNode c = GameCode.node(modClasses.get(i));
        for (MethodNode m : c.methods) if ((m.access & (ACC_STATIC | ACC_ABSTRACT)) == 0 && !m.name.startsWith("<") && !d.names.containsKey(key(m))
                && d.base.methods.stream().noneMatch(x -> key(x).equals(key(m)))) {
            // A default method of the interface: the companion has a copy of its own.
            d.added.put(key(m), m);
            d.names.put(key(m), m.name + "$v" + n++);
        }
        for (String s : c.interfaces) if (modClasses.containsKey(s)) addInterface(s, d);
    }

    static Object zero(String desc) {
        return switch (desc.charAt(0)) { case 'Z' -> false; case 'B' -> (byte) 0; case 'C' -> (char) 0; case 'S' -> (short) 0; case 'I' -> 0; case 'J' -> 0L; case 'F' -> 0F; case 'D' -> 0D; default -> null; };
    }

    /** Second pass: builds the companions and the classes to redefine. */
    void build() throws UnsupportedMixinException {
        Map<String, ClassNode> loose = new LinkedHashMap<>();
        reserve(loose);
        for (Target d : targets) {
            Map<String, MethodNode> byKey = new HashMap<>();
            for (MethodNode m : d.mixed.methods) byKey.put(key(m), m);
            initialValues(d, byKey);
            for (MethodNode m : new ArrayList<>(d.added.values())) if ((m.access & ACC_ABSTRACT) == 0) outside(d, m, d.names.get(key(m)));
            for (MethodNode b : d.base.methods) {
                MethodNode m = byKey.get(key(b));
                if (m == null || (m.access & (ACC_ABSTRACT | ACC_NATIVE)) != 0) continue;
                if (b.name.equals("<clinit>")) continue; // already ran
                inside(d, m);
                if (namesMod(m)) {
                    if (m.name.equals("<init>")) {
                        constructor(d, m);
                        b.instructions = m.instructions; b.tryCatchBlocks = m.tryCatchBlocks; b.maxLocals = m.maxLocals; b.maxStack = m.maxStack;
                        b.localVariables = null; b.visibleLocalVariableAnnotations = null; b.invisibleLocalVariableAnnotations = null;
                        continue;
                    }
                    MethodNode original = byKey.get(key(b));
                    String to = "body$" + b.name + "$v" + n++;
                    outside(d, original, to);
                    trampoline(d, b, to);
                } else {
                    b.instructions = m.instructions; b.tryCatchBlocks = m.tryCatchBlocks; b.maxLocals = m.maxLocals; b.maxStack = m.maxStack;
                    b.localVariables = null; b.visibleLocalVariableAnnotations = null; b.invisibleLocalVariableAnnotations = null;
                }
            }
        }
        detour(loose);
        for (Object[] p : pending) {
            Target to = (Target) p[0], of = (Target) p[1];
            MethodNode c = outside((MethodNode) p[2], (String) p[3], of.name, false);
            rewrite(of, to.companion, c);
            to.companion.methods.add(c);
        }
        for (Target d : targets) {
            define.put(d.companion.name, write(d.companion, true));
            redefine.put(d.name, write(d.base, needFrames.contains(d.name)));
        }
        for (var e : loose.entrySet()) redefine.put(e.getKey(), write(e.getValue(), true));
    }

    /** The names of the moved bodies are needed before writing the companions that call them with super. */
    private void reserve(Map<String, ClassNode> loose) throws UnsupportedMixinException {
        for (Overriding h : overrides) {
            String s = ClassTree.declaring(h.d.name, h.m.name, h.m.desc), k = s + "." + key(h.m);
            reserved.computeIfAbsent(k, x -> new String[] {h.d.companion.name, "original$" + h.m.name.replaceAll("[^\\w$]", "_") + "$v" + n++, withThis(s, h.m.desc)});
        }
        detours.putAll(reserved);
    }
    private final Map<String, String[]> reserved = new HashMap<>();
    private final Set<String> moved = new HashSet<>();

    private void trampoline(Target d, MethodNode b, String to) {
        InsnList l = new InsnList();
        int v = 0;
        boolean isStatic = (b.access & ACC_STATIC) != 0;
        if (!isStatic) l.add(new VarInsnNode(ALOAD, v++));
        for (Type t : Type.getArgumentTypes(b.desc)) { l.add(new VarInsnNode(t.getOpcode(ILOAD), v)); v += t.getSize(); }
        l.add(new InvokeDynamicInsnNode(to, isStatic ? b.desc : withThis(d.name, b.desc), BRIDGE, id, d.companion.name));
        l.add(new InsnNode(Type.getReturnType(b.desc).getOpcode(IRETURN)));
        b.instructions = l; b.tryCatchBlocks = new ArrayList<>(); b.localVariables = null; b.maxLocals = v; b.maxStack = v + 2;
        b.visibleLocalVariableAnnotations = null; b.invisibleLocalVariableAnnotations = null;
    }

    private String erase(String desc) {
        StringBuilder r = new StringBuilder("(");
        for (Type a : Type.getArgumentTypes(desc)) r.append(hasMod(a.getDescriptor()) ? "Ljava/lang/Object;" : a.getDescriptor());
        Type v = Type.getReturnType(desc);
        return r + ")" + (hasMod(v.getDescriptor()) ? "Ljava/lang/Object;" : v.getDescriptor());
    }

    /**
     * A constructor cannot move whole. Each instruction that names a class of the mod becomes a call to the companion,
     * and the constructor sees those objects as Object.
     */
    private void constructor(Target d, MethodNode m) throws UnsupportedMixinException {
        for (TryCatchBlockNode t : m.tryCatchBlocks) if (t.type != null && isMod(t.type)) throw new UnsupportedMixinException("a constructor catches exceptions of the mod: " + d.name);
        for (AbstractInsnNode i : m.instructions.toArray()) {
            if (i instanceof FrameNode f) { for (var l : java.util.Arrays.asList(f.local, f.stack)) if (l != null) l.replaceAll(x -> x instanceof String t && isModType(t) ? "java/lang/Object" : x); continue; }
            String desc = null; // signature of this instruction alone, seen as a static method
            boolean creates = false;
            if (i instanceof InvokeDynamicInsnNode x && x.bsm.getOwner().equals(LINKS)) { x.desc = erase(x.desc); continue; }
            if (i instanceof MethodInsnNode x && (isModType(x.owner) || hasMod(x.desc))) {
                if (x.name.equals("<init>")) {
                    AbstractInsnNode fresh = ClassTree.creationOf(i, x.owner);
                    if (fresh == null) throw new UnsupportedMixinException("a constructor creates an object of the mod in an unknown way: " + d.name);
                    m.instructions.remove(fresh.getNext()); m.instructions.remove(fresh);
                    creates = true;
                    desc = x.desc.substring(0, x.desc.length() - 1) + "L" + x.owner + ";";
                } else desc = x.getOpcode() == INVOKESTATIC ? x.desc : withThis(x.owner, x.desc);
            } else if (i instanceof FieldInsnNode x && (isMod(x.owner) || hasMod(x.desc))) {
                String o = "L" + x.owner + ";";
                desc = switch (x.getOpcode()) { case GETSTATIC -> "()" + x.desc; case PUTSTATIC -> "(" + x.desc + ")V"; case GETFIELD -> "(" + o + ")" + x.desc; default -> "(" + o + x.desc + ")V"; };
            } else if (i instanceof TypeInsnNode x && isModType(x.desc)) {
                if (x.getOpcode() == NEW) continue; // its <init> takes it out
                String t = x.desc.startsWith("[") ? x.desc : "L" + x.desc + ";";
                desc = switch (x.getOpcode()) { case CHECKCAST -> "(Ljava/lang/Object;)" + t; case INSTANCEOF -> "(Ljava/lang/Object;)Z"; default -> "(I)[" + t; };
            } else if (i instanceof LdcInsnNode x && namesMod(x.cst)) desc = "()Ljava/lang/Class;";
            else if (i instanceof InvokeDynamicInsnNode x && hasMod(x.desc)) desc = x.desc;
            if (desc == null) continue;
            MethodNode p = new MethodNode(ACC_STATIC, "part", desc, null, null);
            if (creates) { p.instructions.add(new TypeInsnNode(NEW, ((MethodInsnNode) i).owner)); p.instructions.add(new InsnNode(DUP)); }
            int v = 0;
            for (Type a : Type.getArgumentTypes(desc)) { p.instructions.add(new VarInsnNode(a.getOpcode(ILOAD), v)); v += a.getSize(); }
            p.instructions.add(i.clone(Map.of()));
            p.instructions.add(new InsnNode(Type.getReturnType(desc).getOpcode(IRETURN)));
            p.maxLocals = v; p.maxStack = v + 4;
            String to = "part$v" + n++;
            outside(d, p, to);
            m.instructions.set(i, new InvokeDynamicInsnNode(to, erase(desc), BRIDGE, id, d.companion.name));
        }
        needFrames.add(d.name);
    }

    static String withThis(String owner, String desc) { return "(L" + owner + ";" + desc.substring(1); }

    // --- initial values ---
    private static List<AbstractInsnNode> realCode(MethodNode m) {
        List<AbstractInsnNode> r = new ArrayList<>();
        if (m != null) for (AbstractInsnNode i : m.instructions) if (i.getOpcode() >= 0) r.add(i);
        return r;
    }
    private static String print(AbstractInsnNode i) {
        String s = i.getOpcode() + " ";
        if (i instanceof MethodInsnNode m) return s + m.owner + m.name + m.desc;
        if (i instanceof FieldInsnNode f) return s + f.owner + f.name + f.desc;
        if (i instanceof LdcInsnNode l) return s + l.cst;
        if (i instanceof VarInsnNode v) return s + v.var;
        if (i instanceof TypeInsnNode t) return s + t.desc;
        if (i instanceof InvokeDynamicInsnNode d) return s + d.name + d.desc + List.of(d.bsmArgs);
        return s;
    }
    /** The run of code that is in {@code fresh} and not in {@code before}; null if there is none, empty if more than that changed. */
    private static AbstractInsnNode[] addedRun(MethodNode before, MethodNode fresh) {
        List<AbstractInsnNode> a = realCode(before), b = realCode(fresh);
        if (a.size() == b.size()) return null;
        int i = 0, f = 0;
        while (i < a.size() && i < b.size() && print(a.get(i)).equals(print(b.get(i)))) i++;
        while (f < a.size() - i && f < b.size() - i && print(a.get(a.size() - 1 - f)).equals(print(b.get(b.size() - 1 - f)))) f++;
        if (i + f < a.size()) return new AbstractInsnNode[0]; // not only an addition
        // Lines up the cut: the run of an initializer starts with ALOAD 0 and ends in PUTFIELD.
        int start = i, end = b.size() - f;
        while (start > 0 && end > start && b.get(end - 1).getOpcode() != PUTFIELD && b.get(end - 1).getOpcode() != PUTSTATIC && print(b.get(start - 1)).equals(print(b.get(end - 1)))) { start--; end--; }
        return b.subList(start, end).toArray(AbstractInsnNode[]::new);
    }
    private static MethodNode extract(MethodNode of, AbstractInsnNode[] t, String name, String desc, int access) {
        MethodNode r = new MethodNode(access, name, desc, null, null);
        Map<LabelNode, LabelNode> et = new HashMap<>();
        for (AbstractInsnNode i : of.instructions) if (i instanceof LabelNode l) et.put(l, new LabelNode());
        for (AbstractInsnNode i = t[0]; ; i = i.getNext()) {
            if (!(i instanceof FrameNode) && !(i instanceof LineNumberNode) && i.getOpcode() != RETURN) r.instructions.add(i.clone(et));
            if (i == t[t.length - 1]) break;
        }
        LabelNode end = new LabelNode();
        r.instructions.add(end);
        r.instructions.add(new InsnNode(RETURN));
        r.maxLocals = of.maxLocals; r.maxStack = of.maxStack;
        return r;
    }

    private void initialValues(Target d, Map<String, MethodNode> byKey) throws UnsupportedMixinException {
        MethodNode before = null, fresh = byKey.get("<clinit>()V");
        for (MethodNode m : d.base.methods) if (m.name.equals("<clinit>")) before = m;
        if (fresh != null) {
            AbstractInsnNode[] t = before == null ? realCode(fresh).toArray(AbstractInsnNode[]::new) : addedRun(before, fresh);
            if (t != null) {
                if (t.length == 0) throw new UnsupportedMixinException("changes the static initializer, which already ran: " + d.name);
                MethodNode m = extract(fresh, t, "<clinit>", "()V", ACC_STATIC);
                for (AbstractInsnNode i : m.instructions) if (i.getOpcode() == PUTSTATIC && i instanceof FieldInsnNode f && f.owner.equals(d.name) && !d.fields.containsKey(f.name + f.desc))
                    throw new UnsupportedMixinException("changes a static value that is already set: " + d.name + "." + f.name);
                m.name = "<clinit>";
                moveOut(d, m, "<clinit>", true);
            }
        }
        if (d.indexes.isEmpty()) return;
        for (MethodNode b : d.base.methods) if (b.name.equals("<init>")) {
            AbstractInsnNode[] t = addedRun(b, byKey.get(key(b)));
            if (t == null) continue; // it calls another constructor, or has no initial values
            MethodNode m = t.length == 0 ? null : extract(byKey.get(key(b)), t, "initialize", "()V", 0);
            boolean alone = m != null;
            if (alone) for (AbstractInsnNode i : m.instructions) if (i instanceof VarInsnNode v && v.var > 0 && i.getOpcode() >= ILOAD && i.getOpcode() <= ALOAD || i instanceof MethodInsnNode mi && mi.name.contains("handler$")) alone = false;
            if (alone) {
                if (!d.hasInitializer) outside(d, m, "initialize$graft");
                d.hasInitializer = true;
                // The constructor calls the same code, so it names no class of the mod.
                InsnList l = byKey.get(key(b)).instructions;
                for (AbstractInsnNode i = t[0]; ; ) {
                    AbstractInsnNode following = i.getNext();
                    if (i == t[t.length - 1]) {
                        l.insert(i, new InvokeDynamicInsnNode("initialize$graft", "(L" + d.name + ";)V", BRIDGE, id, d.companion.name));
                        l.insert(i, new VarInsnNode(ALOAD, 0));
                        l.remove(i);
                        break;
                    }
                    if (i.getOpcode() >= 0) l.remove(i);
                    i = following;
                }
                continue;
            }
            warnings.add(d.name + ": objects that already existed start with the new fields at zero");
            return;
        }
    }

    // --- rewriting ---
    private boolean isMod(String internal) { return modClasses.containsKey(internal) || define.containsKey(internal); }
    private boolean hasMod(String desc) {
        for (int i = desc.indexOf('L'); i >= 0; i = desc.indexOf('L', i)) { int f = desc.indexOf(';', i); if (f < 0) return false; if (isMod(desc.substring(i + 1, f))) return true; i = f; }
        return false;
    }
    private boolean namesMod(Object o) {
        if (o instanceof Handle h) return isMod(h.getOwner()) || hasMod(h.getDesc());
        if (o instanceof Type t) return hasMod(t.getDescriptor());
        return false;
    }
    private boolean isModType(String t) { return t.startsWith("[") ? hasMod(t) : isMod(t); }
    private boolean namesMod(MethodNode m) {
        for (TryCatchBlockNode t : m.tryCatchBlocks) if (t.type != null && isMod(t.type)) return true;
        for (AbstractInsnNode i : m.instructions) {
            if (i instanceof MethodInsnNode x && (isModType(x.owner) || hasMod(x.desc))) return true;
            if (i instanceof FieldInsnNode x && (isMod(x.owner) || hasMod(x.desc))) return true;
            if (i instanceof TypeInsnNode x && isModType(x.desc)) return true;
            if (i instanceof MultiANewArrayInsnNode x && hasMod(x.desc)) return true;
            if (i instanceof LdcInsnNode x && namesMod(x.cst)) return true;
            if (i instanceof InvokeDynamicInsnNode x) { if (hasMod(x.desc)) return true; for (Object a : x.bsmArgs) if (namesMod(a)) return true; }
        }
        return false;
    }

    private static MethodNode copy(MethodNode m) {
        MethodNode c = new MethodNode(ASM9, m.access, m.name, m.desc, null, null);
        m.accept(c);
        return c;
    }

    /** A method that stays in the class of the game: what was added is reached through links. */
    private void inside(Target d, MethodNode original) throws UnsupportedMixinException {
        MethodNode m = original;
        boolean constructing = m.name.equals("<init>");
        for (AbstractInsnNode i : m.instructions.toArray()) {
            AbstractInsnNode fresh = null;
            if (i instanceof MethodInsnNode x && x.owner.equals(d.name) && d.names.containsKey(x.name + x.desc)) {
                fresh = new InvokeDynamicInsnNode(d.names.get(x.name + x.desc), x.getOpcode() == INVOKESTATIC ? x.desc : withThis(d.name, x.desc), BRIDGE, id, d.companion.name);
            } else if (i instanceof FieldInsnNode x && x.owner.equals(d.name) && d.fields.containsKey(x.name + x.desc)) {
                fresh = addedField(d, x, constructing, true);
            } else if (i instanceof InvokeDynamicInsnNode x) {
                boolean moves = false;
                for (Object a : x.bsmArgs) if (namesMod(a) || a instanceof Handle h && h.getOwner().equals(d.name) && d.names.containsKey(h.getName() + h.getDesc())) moves = true;
                if (moves && !hasMod(x.desc)) {
                    // The factory of the lambda moves; the class of the game only gets the finished object.
                    MethodNode f = new MethodNode(ACC_STATIC, "factory", x.desc, null, null);
                    int v = 0;
                    for (Type t : Type.getArgumentTypes(x.desc)) { f.instructions.add(new VarInsnNode(t.getOpcode(ILOAD), v)); v += t.getSize(); }
                    f.instructions.add(new InvokeDynamicInsnNode(x.name, x.desc, x.bsm, x.bsmArgs));
                    f.instructions.add(new InsnNode(Type.getReturnType(x.desc).getOpcode(IRETURN)));
                    f.maxLocals = v; f.maxStack = v + 2;
                    String to = "factory$v" + n++;
                    outside(d, f, to);
                    fresh = new InvokeDynamicInsnNode(to, x.desc, BRIDGE, id, d.companion.name);
                }
            }
            if (fresh != null) m.instructions.set(i, fresh);
        }
    }

    private AbstractInsnNode addedField(Target d, FieldInsnNode x, boolean constructing, boolean inGame) {
        FieldNode f = d.fields.get(x.name + x.desc);
        boolean reads = x.getOpcode() == GETFIELD || x.getOpcode() == GETSTATIC;
        if ((f.access & ACC_STATIC) != 0) {
            if (!inGame) return new FieldInsnNode(x.getOpcode(), d.companion.name, x.name, x.desc);
            return new InvokeDynamicInsnNode(x.name, reads ? "()" + x.desc : "(" + x.desc + ")V", STATIC_FIELD, id, d.companion.name);
        }
        String owner = "L" + d.name + ";";
        return new InvokeDynamicInsnNode("addedField", reads ? "(" + owner + ")" + x.desc : "(" + owner + x.desc + ")V", FIELD, id, d.name, d.indexes.indexOf(x.name + x.desc), constructing ? 1 : 0);
    }

    private void outside(Target d, MethodNode m, String to) throws UnsupportedMixinException { moveOut(d, m, to, false); }

    /** Moves a method to the companion, as a static one. */
    private void moveOut(Target d, MethodNode m, String to, boolean clinit) throws UnsupportedMixinException {
        MethodNode c = outside(m, to, d.name, clinit);
        rewrite(d, d.companion, c);
        d.companion.methods.add(c);
    }

    private static MethodNode outside(MethodNode m, String to, String owner, boolean clinit) {
        MethodNode c = copy(m);
        boolean isStatic = (m.access & ACC_STATIC) != 0;
        c.access = clinit ? ACC_STATIC : ACC_PUBLIC | ACC_STATIC;
        c.name = to;
        if (!isStatic) c.desc = withThis(owner, m.desc);
        c.localVariables = null; c.signature = null;
        c.visibleAnnotations = c.invisibleAnnotations = null; c.visibleParameterAnnotations = c.invisibleParameterAnnotations = null; c.parameters = null;
        c.invisibleAnnotableParameterCount = c.visibleAnnotableParameterCount = 0;
        return c;
    }

    /** The target that got this member: the named class or one of its parents. */
    private Target targetOf(String owner, String key, boolean method) {
        for (String c = owner; c != null && !c.equals("java/lang/Object") && !c.startsWith("["); c = ClassTree.parent(c, modClasses))
            for (Target d : targets) if (d.name.equals(c) && (method ? d.names.containsKey(key) : d.fields.containsKey(key))) return d;
        return null;
    }

    /** For all code that runs outside the class of the game: the companion and the classes of the mod. */
    private boolean changed, frames;
    private void rewrite(Target d, ClassNode to, MethodNode m) throws UnsupportedMixinException {
        for (AbstractInsnNode i : m.instructions.toArray()) {
            AbstractInsnNode fresh = null;
            if (i instanceof MethodInsnNode x) {
                boolean own = d != null && x.owner.equals(d.name);
                Target of = x.name.equals("<init>") || isMod(x.owner) ? null : targetOf(x.owner, x.name + x.desc, true);
                if (of != null) {
                    fresh = new MethodInsnNode(INVOKESTATIC, of.companion.name, of.names.get(x.name + x.desc), x.getOpcode() == INVOKESTATIC ? x.desc : withThis(of.name, x.desc), false);
                } else if (addedInterfaces.containsKey(x.owner) && x.getOpcode() == INVOKEINTERFACE) {
                    fresh = new InvokeDynamicInsnNode(x.name, "(Ljava/lang/Object;" + x.desc.substring(1), INTERFACE, id, x.owner, x.desc);
                } else if (x.owner.equals("java/util/ServiceLoader") && x.name.equals("load") && !x.desc.contains("ModuleLayer")) {
                    m.instructions.insertBefore(i, new LdcInsnNode(id));
                    fresh = new MethodInsnNode(INVOKESTATIC, LINKS, "services", x.desc.replace(")", "Ljava/lang/String;)"), false);
                } else if (x.getOpcode() == INVOKESPECIAL && !x.name.equals("<init>")) {
                    String[] o = d == null || own ? null : detours.get(ClassTree.declaring(d.name, x.name, x.desc) + "." + x.name + x.desc);
                    if (o != null) fresh = new MethodInsnNode(INVOKESTATIC, o[0], o[1], o[2], false);
                    else if (d != null) {
                        boolean isPrivate = own && ClassTree.isPrivate(d.base, x.name + x.desc);
                        fresh = member(x.name, withThis(d.name, x.desc), x.owner, x.desc, isPrivate ? Links.VIRTUAL : Links.SUPER, d.name);
                    }
                } else if (!isMod(x.owner) && !x.owner.startsWith("[") && ClassTree.unreachable(x.owner, x.name, x.desc, to, modClasses)) {
                    if (x.name.equals("<init>")) {
                        AbstractInsnNode created = ClassTree.creationOf(i, x.owner);
                        if (created == null) throw new UnsupportedMixinException("hidden constructor of " + x.owner + " in " + to.name);
                        frames = true;
                        m.instructions.remove(created.getNext());
                        m.instructions.remove(created);
                        fresh = member("create", x.desc.substring(0, x.desc.length() - 1) + "L" + x.owner + ";", x.owner, x.desc, Links.NEW_OBJECT, "");
                    } else fresh = x.getOpcode() == INVOKESTATIC ? member(x.name, x.desc, x.owner, x.desc, Links.CALL_STATIC, "") : member(x.name, withThis(x.owner, x.desc), x.owner, x.desc, Links.VIRTUAL, "");
                }
            } else if (i instanceof FieldInsnNode x) {
                Target of = isMod(x.owner) ? null : targetOf(x.owner, x.name + x.desc, false);
                if (of != null) fresh = addedField(of, x, m.name.equals("initialize$graft"), false);
                else if (!isMod(x.owner) && ClassTree.unreachable(x, to, modClasses)) {
                    String l = "L" + x.owner + ";";
                    fresh = switch (x.getOpcode()) {
                        case GETFIELD -> member(x.name, "(" + l + ")" + x.desc, x.owner, x.desc, Links.GET, "");
                        case PUTFIELD -> member(x.name, "(" + l + x.desc + ")V", x.owner, x.desc, Links.SET, "");
                        case GETSTATIC -> member(x.name, "()" + x.desc, x.owner, x.desc, Links.GET_STATIC, "");
                        default -> member(x.name, "(" + x.desc + ")V", x.owner, x.desc, Links.SET_STATIC, "");
                    };
                }
            } else if (i instanceof TypeInsnNode x && addedInterfaces.containsKey(x.desc)) {
                if (x.getOpcode() == CHECKCAST) fresh = new InvokeDynamicInsnNode("as", "(Ljava/lang/Object;)Ljava/lang/Object;", TYPE, id, x.desc);
                else if (x.getOpcode() == INSTANCEOF) fresh = new InvokeDynamicInsnNode("is", "(Ljava/lang/Object;)Z", TYPE, id, x.desc);
            } else if (i instanceof InvokeDynamicInsnNode x) {
                boolean lambda = x.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory");
                for (int k = 0; k < x.bsmArgs.length; k++) {
                    if (x.bsmArgs[k] instanceof Handle h) { x.bsmArgs[k] = handle(d, to, h, lambda); changed |= x.bsmArgs[k] != h; }
                    // The lambda would cast to the added interface, and the JVM would refuse.
                    else if (lambda && k == 2 && !withoutAdded(((Type) x.bsmArgs[k]).getDescriptor()).equals(((Type) x.bsmArgs[k]).getDescriptor())) {
                        Type[] sam = ((Type) x.bsmArgs[0]).getArgumentTypes(), inst = ((Type) x.bsmArgs[2]).getArgumentTypes();
                        for (int a = 0; a < inst.length; a++) if (inst[a].getSort() == Type.OBJECT && addedInterfaces.containsKey(inst[a].getInternalName())) inst[a] = sam[a];
                        x.bsmArgs[k] = Type.getMethodType(((Type) x.bsmArgs[2]).getReturnType(), inst);
                        changed = true;
                    }
                }
            }
            if (fresh != null) { m.instructions.set(i, fresh); changed = true; }
        }
    }

    private InvokeDynamicInsnNode member(String name, String t, String owner, String desc, int op, String from) {
        return new InvokeDynamicInsnNode(name, t, MEMBER, owner.replace('/', '.'), desc, op, from.replace('/', '.'));
    }

    private String withoutAdded(String desc) {
        StringBuilder r = new StringBuilder("(");
        for (Type a : Type.getArgumentTypes(desc)) r.append(a.getSort() == Type.OBJECT && addedInterfaces.containsKey(a.getInternalName()) ? "Ljava/lang/Object;" : a.getDescriptor());
        return r + ")" + Type.getReturnType(desc);
    }

    private Handle handle(Target d, ClassNode to, Handle original, boolean lambda) throws UnsupportedMixinException {
        Handle h = redirect(to, original);
        if (!lambda || h.getTag() != H_INVOKESTATIC || withoutAdded(h.getDesc()).equals(h.getDesc())) return h;
        MethodNode p = new MethodNode(ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC, "step$v" + n++, withoutAdded(h.getDesc()), null, null);
        int v = 0;
        for (Type a : Type.getArgumentTypes(h.getDesc())) { p.instructions.add(new VarInsnNode(a.getOpcode(ILOAD), v)); v += a.getSize(); }
        p.instructions.add(new MethodInsnNode(INVOKESTATIC, h.getOwner(), h.getName(), h.getDesc(), h.isInterface()));
        p.instructions.add(new InsnNode(Type.getReturnType(h.getDesc()).getOpcode(IRETURN)));
        p.maxLocals = v; p.maxStack = v + 2;
        to.methods.add(p);
        return new Handle(H_INVOKESTATIC, to.name, p.name, p.desc, (to.access & ACC_INTERFACE) != 0);
    }

    private Handle redirect(ClassNode to, Handle h) throws UnsupportedMixinException {
        Target of = h.getName().equals("<init>") || isMod(h.getOwner()) ? null : targetOf(h.getOwner(), h.getName() + h.getDesc(), true);
        if (of != null)
            return new Handle(H_INVOKESTATIC, of.companion.name, of.names.get(h.getName() + h.getDesc()), h.getTag() == H_INVOKESTATIC ? h.getDesc() : withThis(of.name, h.getDesc()), false);
        if (h.getTag() <= H_PUTSTATIC) return h;
        boolean added = addedInterfaces.containsKey(h.getOwner()) && h.getTag() == H_INVOKEINTERFACE;
        if (!added && (isMod(h.getOwner()) || h.getOwner().startsWith("[") || !ClassTree.unreachable(h.getOwner(), h.getName(), h.getDesc(), to, modClasses))) return h;
        // A lambda only takes methods its class may call, so it gets one in between.
        boolean isStatic = h.getTag() == H_INVOKESTATIC, creates = h.getTag() == H_NEWINVOKESPECIAL;
        String t = creates ? h.getDesc().substring(0, h.getDesc().length() - 1) + "L" + h.getOwner() + ";" : isStatic ? h.getDesc() : withThis(h.getOwner(), h.getDesc());
        MethodNode p = new MethodNode(ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC, "step$v" + n++, t, null, null);
        int v = 0;
        for (Type a : Type.getArgumentTypes(t)) { p.instructions.add(new VarInsnNode(a.getOpcode(ILOAD), v)); v += a.getSize(); }
        p.instructions.add(added ? new InvokeDynamicInsnNode(h.getName(), "(Ljava/lang/Object;" + h.getDesc().substring(1), INTERFACE, id, h.getOwner(), h.getDesc())
                : member(creates ? "create" : h.getName(), t, h.getOwner(), h.getDesc(), creates ? Links.NEW_OBJECT : isStatic ? Links.CALL_STATIC : Links.VIRTUAL, ""));
        p.instructions.add(new InsnNode(Type.getReturnType(t).getOpcode(IRETURN)));
        p.maxLocals = v; p.maxStack = v + 2;
        to.methods.add(p);
        return new Handle(H_INVOKESTATIC, to.name, p.name, t, (to.access & ACC_INTERFACE) != 0);
    }

    /** Classes of the mod load almost as they are. Only the uses of added interfaces, services and hidden members change. */
    synchronized byte[] modClass(String internal, byte[] raw) throws UnsupportedMixinException {
        ClassNode c = new ClassNode();
        new ClassReader(raw).accept(c, ClassReader.EXPAND_FRAMES);
        changed = frames = false;
        if (opened.contains(internal)) { open(c); changed = true; }
        Map<String, String> accessors = staticAccessors(c);
        for (MethodNode m : new ArrayList<>(c.methods)) {
            if (accessors.containsKey(key(m))) continue;
            rewrite(null, c, m);
        }
        return changed || !accessors.isEmpty() ? write(c, frames) : raw;
    }

    private static int opened(int a) { return (a & ACC_PRIVATE) != 0 ? a : a & ~ACC_PROTECTED | ACC_PUBLIC; }
    private static void open(ClassNode c) {
        c.access = opened(c.access);
        for (MethodNode m : c.methods) if (!m.name.equals("<clinit>")) m.access = opened(m.access);
        for (FieldNode f : c.fields) f.access = opened(f.access);
    }

    /** Static @Invoker and @Accessor: Mixin replaces their body with a call to the target. */
    private Map<String, String> staticAccessors(ClassNode c) {
        Map<String, String> r = new HashMap<>();
        if ((c.access & ACC_INTERFACE) == 0) return r;
        for (MethodNode m : c.methods) if ((m.access & ACC_STATIC) != 0 && m.visibleAnnotations != null && m.visibleAnnotations.stream().anyMatch(a -> a.desc.endsWith("gen/Accessor;") || a.desc.endsWith("gen/Invoker;"))) {
            for (Target d : targets) if (addedInterfaces.getOrDefault(c.name, Set.of()).contains(d.name)) for (var e : d.names.entrySet()) {
                String plain = e.getKey().substring(0, e.getKey().indexOf('('));
                if (!e.getKey().endsWith(m.desc) || !(plain.equals(m.name) || plain.startsWith(m.name + "$"))) continue;
                m.instructions = new InsnList(); m.tryCatchBlocks.clear(); m.localVariables = null;
                int v = 0;
                for (Type a : Type.getArgumentTypes(m.desc)) { m.instructions.add(new VarInsnNode(a.getOpcode(ILOAD), v)); v += a.getSize(); }
                m.instructions.add(new MethodInsnNode(INVOKESTATIC, d.companion.name, e.getValue(), m.desc, false));
                m.instructions.add(new InsnNode(Type.getReturnType(m.desc).getOpcode(IRETURN)));
                m.maxLocals = v; m.maxStack = v + 2;
                r.put(key(m), e.getValue());
            }
        }
        return r;
    }

    byte[] write(ClassNode c, boolean frames) throws UnsupportedMixinException {
        ClassWriter w = new ClassWriter(frames ? ClassWriter.COMPUTE_FRAMES : ClassWriter.COMPUTE_MAXS) {
            @Override protected String getCommonSuperClass(String a, String b) { return ClassTree.common(a, b, modClasses); }
        };
        // A link that takes or returns an added interface would do a real cast, and the class of the game does not have it.
        for (MethodNode m : c.methods) for (AbstractInsnNode i : m.instructions) if (i instanceof InvokeDynamicInsnNode x && x.bsm.getOwner().equals(LINKS)) {
            Type r = Type.getReturnType(x.desc);
            x.desc = withoutAdded(x.desc);
            if (r.getSort() == Type.OBJECT && addedInterfaces.containsKey(r.getInternalName())) x.desc = x.desc.substring(0, x.desc.indexOf(')') + 1) + "Ljava/lang/Object;";
        }
        try { c.accept(w); } catch (ArrayIndexOutOfBoundsException e) { throw new UnsupportedMixinException("cannot take apart an initial value of " + c.name); }
        return w.toByteArray();
    }
}
