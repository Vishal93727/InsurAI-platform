import java.lang.reflect.*;
import java.util.*;
import org.junit.jupiter.api.*;

public class TestRunner {
    public static void main(String[] args) throws Exception {
        int pass = 0, fail = 0; List<String> failures = new ArrayList<>();
        for (String cn : args) {
            Class<?> c = Class.forName(cn);
            List<Method> before = new ArrayList<>(), tests = new ArrayList<>();
            for (Method m : c.getDeclaredMethods()) {
                if (m.isAnnotationPresent(BeforeEach.class)) before.add(m);
                if (m.isAnnotationPresent(Test.class)) tests.add(m);
            }
            tests.sort(Comparator.comparing(Method::getName));
            for (Method t : tests) {
                String id = c.getSimpleName() + "." + t.getName();
                try {
                    Constructor<?> k = c.getDeclaredConstructor(); k.setAccessible(true);
                    Object o = k.newInstance();
                    for (Method b : before) { b.setAccessible(true); b.invoke(o); }
                    t.setAccessible(true); t.invoke(o);
                    pass++;
                } catch (InvocationTargetException e) { fail++; failures.add(id + "  ->  " + e.getCause()); }
                catch (Throwable e) { fail++; failures.add(id + "  ->  " + e); }
            }
        }
        failures.forEach(f -> System.out.println("FAIL " + f));
        System.out.println("tests: " + (pass + fail) + ", passed: " + pass + ", failed: " + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
}
