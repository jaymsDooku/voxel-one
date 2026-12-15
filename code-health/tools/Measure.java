import java.nio.file.Files;
import java.nio.file.Path;
import java.util.StringJoiner;

import net.sourceforge.pmd.PMDConfiguration;
import net.sourceforge.pmd.PmdAnalysis;
import net.sourceforge.pmd.cpd.CPDConfiguration;
import net.sourceforge.pmd.cpd.CpdAnalysis;
import net.sourceforge.pmd.lang.ast.Node;
import net.sourceforge.pmd.lang.document.FileId;
import net.sourceforge.pmd.lang.java.ast.*;
import net.sourceforge.pmd.lang.java.metrics.JavaMetrics;
import net.sourceforge.pmd.lang.java.rule.AbstractJavaRule;
import net.sourceforge.pmd.lang.rule.RuleSet;

import static net.sourceforge.pmd.lang.metrics.MetricsUtil.computeMetric;

/** A single-threaded PMD visitor. Emit facts even for methods below rule thresholds. */
public final class Measure extends AbstractJavaRule {
    private static Path root;

    private static String relative(FileId file) {
        return root.relativize(Path.of(file.getAbsolutePath())).toString().replace('\\', '/');
    }

    private static String signature(ASTExecutableDeclaration method) {
        var parameters = new StringJoiner(",", "(", ")");
        for (var parameter : method.getFormalParameters()) {
            var type = parameter.getTypeNode();
            String text = type.getTextDocument().sliceOriginalText(type.getTextRegion()).toString();
            parameters.add(text.replaceAll("\\s+", "") + (parameter.isVarargs() ? "..." : ""));
        }
        return method.getName() + parameters;
    }

    private static int nesting(ASTExecutableDeclaration method) {
        int max = 0;
        for (Node node : method.descendants()) {
            if (!control(node)) continue;
            int depth = 1;
            for (Node parent = node.getParent(); parent != method; parent = parent.getParent()) {
                if (control(parent)) depth++;
            }
            max = Math.max(max, depth);
        }
        return max;
    }

    private static boolean control(Node node) {
        return node instanceof ASTIfStatement || node instanceof ASTLoopStatement
                || node instanceof ASTSwitchStatement || node instanceof ASTSwitchExpression
                || node instanceof ASTCatchClause || node instanceof ASTConditionalExpression;
    }

    @Override
    public Object visit(ASTCompilationUnit unit, Object data) {
        String file = relative(unit.getTextDocument().getFileId());
        System.out.println("file\t" + file + "\t" + unit.getPackageName());
        for (var imp : unit.descendants(ASTImportDeclaration.class)) {
            System.out.printf("import\t%s\t%s\t%b%n", file, imp.getImportedName(), imp.isImportOnDemand());
        }
        for (var type : unit.descendants(ASTTypeDeclaration.class).crossFindBoundaries()) {
            String name = type.getBinaryName();
            var span = type.getTextDocument().toLocation(type.getTextRegion());
            System.out.printf("class\t%s\t%s\t%d\t%d%n", file, name, span.getStartLine(), span.getEndLine());
            for (var method : type.getOperations()) {
                if (method.getBody() == null) continue;
                var body = method.getTextDocument().toLocation(method.getTextRegion());
                System.out.printf("method\t%s\t%s\t%s\t%d\t%d\t%d\t%d\t%d%n",
                        file, name, signature(method), body.getStartLine(), body.getEndLine(),
                        computeMetric(JavaMetrics.CYCLO, method),
                        computeMetric(JavaMetrics.COGNITIVE_COMPLEXITY, method), nesting(method));
            }
        }
        unit.descendants(ASTClassType.class).crossFindBoundaries().toStream()
                .map(ASTClassType::getSimpleName).distinct().sorted()
                .forEach(name -> System.out.println("type\t" + file + "\t" + name));
        return data;
    }

    public static void main(String[] args) throws Exception {
        root = Path.of(args[0]).toAbsolutePath().normalize();
        var files = Files.readAllLines(Path.of(args[1])).stream().map(root::resolve).toList();
        var config = new PMDConfiguration();
        config.setThreads(0);
        config.setIgnoreIncrementalAnalysis(true);
        try (var analysis = PmdAnalysis.create(config)) {
            var rule = new Measure();
            rule.setLanguage(net.sourceforge.pmd.lang.LanguageRegistry.PMD.getLanguageById("java"));
            analysis.addRuleSet(RuleSet.forSingleRule(rule));
            for (var file : files) analysis.files().addFile(file);
            var report = analysis.performAnalysisAndCollectReport();
            if (!report.getProcessingErrors().isEmpty() || !report.getConfigurationErrors().isEmpty())
                throw new IllegalStateException("PMD failed: " + report.getProcessingErrors()
                        + report.getConfigurationErrors());
        }

        var duplicates = new CPDConfiguration();
        duplicates.setMinimumTileSize(Integer.parseInt(args[2]));
        try (var cpd = CpdAnalysis.create(duplicates)) {
            for (var file : files) cpd.files().addFile(file);
            cpd.performAnalysis(report -> {
                if (!report.getProcessingErrors().isEmpty())
                    throw new IllegalStateException("CPD failed: " + report.getProcessingErrors());
                int group = 0;
                for (var match : report.getMatches()) {
                    group++;
                    for (var mark : match) {
                        var loc = mark.getLocation();
                        System.out.printf("copy\t%d\t%s\t%d\t%d\t%d%n", group,
                                relative(loc.getFileId()), loc.getStartLine(), loc.getEndLine(), match.getTokenCount());
                    }
                }
            });
        }
    }
}
