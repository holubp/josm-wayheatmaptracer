import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TagFilter;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/** Discovers the exact public JUnit methods and dynamic test containers without running tests. */
class PublicJUnitInventory {
    public static void main(String[] args) throws Exception {
        Set<Path> roots = new HashSet<>();
        for (int i = 1; i < args.length; i++) {
            roots.add(Path.of(args[i]));
        }
        TestPlan plan = LauncherFactory.create().discover(LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectClasspathRoots(roots))
                .filters(TagFilter.excludeTags("private-fixture"))
                .build());
        List<String> rows = new ArrayList<>();
        for (TestIdentifier root : plan.getRoots()) {
            for (TestIdentifier identifier : plan.getDescendants(root)) {
                // Jupiter methods either execute directly or own a dynamic container, e.g.
                // for a parameterized test whose invocations only exist during execution.
                if (identifier.getSource().orElse(null) instanceof MethodSource method) {
                    String kind = identifier.isTest() ? "test" : "template";
                    rows.add(method.getClassName() + "\t" + kind + "\t" + identifier.getLegacyReportingName());
                } else if (identifier.isTest()) {
                    throw new IllegalStateException("A public JUnit test lacks a method identity");
                }
            }
        }
        rows.sort(String::compareTo);
        Files.write(Path.of(args[0]), rows, StandardCharsets.UTF_8);
    }
}
