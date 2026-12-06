import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

/**
 * Another tool in the game (a client's own agent, say) reloading a class: retransforming starts
 * again from the class file, so Prism's patch in it is gone afterwards. The argument names the class.
 */
public final class RetransformAgent {
    public static void agentmain(String className, Instrumentation inst) throws Exception {
        ClassFileTransformer leaveAsIs = new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain pd, byte[] bytes) {
                return null;   // no change of its own
            }
        };
        inst.addTransformer(leaveAsIs, true);
        try {
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (c.getName().equals(className)) {
                    inst.retransformClasses(c);
                    System.out.println("RETRANSFORMED " + className);
                }
            }
        } finally {
            inst.removeTransformer(leaveAsIs);
        }
    }
}
