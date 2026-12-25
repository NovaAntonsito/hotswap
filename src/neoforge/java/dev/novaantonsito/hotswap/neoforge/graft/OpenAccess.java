package dev.novaantonsito.hotswap.neoforge.graft;

import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.Experiment;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Set;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * HotSwap has no mixins of its own. This is the only place that runs before the first class of the game, and does
 * something only in the experimental mode: classes, fields, constructors and static methods of the game become
 * public, so the access transformer of a mod that comes later is already granted. Instance methods stay as they
 * are, because making them public would change which one is called.
 */
public final class OpenAccess implements IMixinConfigPlugin {
    private static final Logger LOGGER = LogUtils.getLogger();

    @Override
    public void onLoad(String mixinPackage) {
        if (FMLLoader.getDist() != Dist.CLIENT) return;
        Experiment.starting(FMLPaths.CONFIGDIR.get().resolve("hotswap.properties"));
        if (!Experiment.wanted()) return;
        try {
            GameCode.attach(FMLPaths.GAMEDIR.get().resolve(".hotswap"));
            GameCode.instrumentation().addTransformer(new Opener(), true);
            Experiment.started(true);
            LOGGER.info("HotSwap can change mods with mixins in this session (experimental)");
        } catch (Throwable t) {
            Experiment.started(false);
            LOGGER.error("The experimental mode of HotSwap does not work here, so it stays off", t);
        }
    }

    private static final class Opener implements ClassFileTransformer {
        private static int open(int access) { return access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED) | Opcodes.ACC_PUBLIC; }

        @Override
        public byte[] transform(Module module, ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
            if (name == null || !(name.startsWith("net/minecraft/") || name.startsWith("com/mojang/") || name.startsWith("net/neoforged/neoforge/"))) return null;
            ClassReader reader = new ClassReader(bytes);
            ClassWriter writer = new ClassWriter(reader, 0);
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public void visit(int version, int access, String self, String signature, String parent, String[] interfaces) {
                    boolean mustBeFinal = (access & Opcodes.ACC_ENUM) != 0 || "java/lang/Record".equals(parent);
                    super.visit(version, mustBeFinal ? open(access) : open(access) & ~Opcodes.ACC_FINAL, self, signature, parent, interfaces);
                }

                @Override
                public FieldVisitor visitField(int access, String field, String type, String signature, Object value) {
                    return super.visitField(open(access), field, type, signature, value);
                }

                @Override
                public MethodVisitor visitMethod(int access, String method, String type, String signature, String[] exceptions) {
                    boolean opens = method.equals("<init>") || ((access & Opcodes.ACC_STATIC) != 0 && !method.equals("<clinit>"));
                    return super.visitMethod(opens ? open(access) : access, method, type, signature, exceptions);
                }
            }, 0);
            return writer.toByteArray();
        }
    }

    @Override
    public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String target, String mixin) { return true; }

    @Override
    public void acceptTargets(Set<String> mine, Set<String> others) {}

    @Override
    public List<String> getMixins() { return null; }

    @Override
    public void preApply(String target, ClassNode type, String mixin, IMixinInfo info) {}

    @Override
    public void postApply(String target, ClassNode type, String mixin, IMixinInfo info) {}
}
