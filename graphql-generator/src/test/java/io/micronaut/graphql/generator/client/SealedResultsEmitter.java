package io.micronaut.graphql.generator.client;

import io.micronaut.graphql.generator.client.ClientModel.ComponentModel;
import io.micronaut.graphql.generator.client.ClientModel.PossibleTypeModel;
import io.micronaut.graphql.generator.client.ClientModel.RecordModel;
import io.micronaut.graphql.generator.client.ClientModel.TypeRef;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * An emitter as another library would write it, from the model alone: a selection on an interface or union becomes a
 * sealed interface with a record for each object type.
 */
final class SealedResultsEmitter implements ClientEmitter {

    @Override
    public String name() {
        return "sealed";
    }

    @Override
    public Map<String, String> emit(ClientModel model) {
        return model.operations().stream().collect(Collectors.toMap(operation -> operation.name() + ".java",
            operation -> "package " + model.packageName() + ";\n\n" + type(operation)));
    }

    private static String type(RecordModel record) {
        String nested = record.nested().stream().map(SealedResultsEmitter::type).collect(Collectors.joining());
        if (record.possibleTypes().isEmpty()) {
            return record(record.name(), record.components(), "") + " {\n" + nested + "}\n";
        }
        StringBuilder out = new StringBuilder("public sealed interface " + record.name() + " {\n");
        for (PossibleTypeModel type : record.possibleTypes()) {
            out.append(record(type.javaName(), type.components(), " implements " + record.name())).append(" {}\n");
        }
        return out + nested + "}\n";
    }

    private static String record(String name, List<ComponentModel> components, String implemented) {
        return "public record " + name + components.stream().map(component -> type(component.type()) + " " + component.javaName())
            .collect(Collectors.joining(", ", "(", ")")) + implemented;
    }

    private static String type(TypeRef type) {
        return switch (type) {
            case TypeRef.Primitive primitive -> primitive.name();
            case TypeRef.ClassRef ref -> annotated(ref.qualifiedName().replace('$', '.'), ref.nullable());
            case TypeRef.ListRef ref -> annotated("java.util.List", ref.nullable()) + "<" + type(ref.element()) + ">";
        };
    }

    private static String annotated(String name, boolean nullable) {
        int simple = name.lastIndexOf('.') + 1;
        return nullable ? name.substring(0, simple) + "@org.jspecify.annotations.Nullable " + name.substring(simple) : name;
    }
}
