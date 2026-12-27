package dev.minebot.release;

import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.Utf8Entry;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import static dev.minebot.release.DistributionVerifier.require;

/** A named jar with a forged manifest must fail even if both remaps were misconfigured. */
final class RemappedClasses {
    private static final Pattern GAME_TYPE = Pattern.compile("net[./]minecraft[./]([\\w$./]+)");
    private static final Pattern INTERMEDIARY = Pattern.compile("(class_\\d+|server/MinecraftServer)(\\$(class_)?\\d+)*");
    private static final Pattern TARGET = Pattern.compile("^Lnet/minecraft/[^;]+;([\\w$]+)([:(])");

    static void check(String name, byte[] bytes, int javaVersion) {
        var model = ProductionClasses.checkIdentity(name, bytes, javaVersion);
        // Cover descriptors, generic signatures, anonymous classes and string-valued @Mixin/@At targets.
        for (var constant : model.constantPool()) {
            if (!(constant instanceof Utf8Entry text) || !text.stringValue().contains("minecraft")) continue;
            var match = GAME_TYPE.matcher(text);
            while (match.find()) {
                String type = match.group(1).replace('.', '/');
                require(INTERMEDIARY.matcher(type).matches(), "Named game class " + type + " in " + name);
            }
            var target = TARGET.matcher(text);
            if (target.find()) {
                String prefix = target.group(2).equals(":") ? "field_" : "method_";
                require(target.group(1).matches(prefix + "\\d+"), "Named @At target " + text + " in " + name);
            }
        }
        if (name.startsWith("dev/minebot/mixin/") && !name.contains("$")) checkMixin(name, model);
    }

    private static void checkMixin(String name, ClassModel model) {
        require(model.findAttribute(Attributes.runtimeInvisibleAnnotations()).stream()
                .flatMap(a -> a.annotations().stream())
                .anyMatch(a -> a.className().equalsString("Lorg/spongepowered/asm/mixin/Mixin;")),
                "Missing @Mixin in " + name);
        Set<String> selectors = new HashSet<>();
        for (var method : model.methods()) {
            var annotations = method.findAttribute(Attributes.runtimeVisibleAnnotations())
                    .map(a -> a.annotations()).orElse(List.of());
            for (var annotation : annotations) {
                String kind = annotation.className().stringValue();
                boolean accessor = kind.endsWith("/Accessor;");
                boolean invoker = kind.endsWith("/Invoker;");
                for (var element : annotation.elements()) {
                    if (element.name().equalsString("method") && element.value() instanceof AnnotationValue.OfArray array) {
                        for (var item : array.values()) {
                            String selector = ((AnnotationValue.OfString) item).stringValue();
                            selectors.add(selector);
                        }
                    } else if (element.name().equalsString("value") && (accessor || invoker)) {
                        String member = ((AnnotationValue.OfString) element.value()).stringValue();
                        require(member.matches(accessor ? "field_\\d+" : "method_\\d+"), "Wrong member " + member + " in " + name);
                        selectors.add(member);
                    }
                }
            }
        }
        require(!selectors.isEmpty(), "Missing Mixin selector in " + name);
        // Carpet owns the command methods, but its typed teleport and tick override Minecraft methods.
        if (name.equals("dev/minebot/mixin/MovementHook.class")) {
            String teleport = "method_61275(Lnet/minecraft/class_5454;)Lnet/minecraft/class_3222;";
            require(selectors.size() == 2 && selectors.contains(teleport)
                    && (selectors.contains("method_5773") || selectors.contains("method_5773()V")),
                    "Wrong Carpet movement hooks " + selectors);
        } else if (name.equals("dev/minebot/mixin/PlayerCommandGuard.class")) {
            String descriptor = "(Lcom/mojang/brigadier/context/CommandContext;)Z";
            require(selectors.equals(Set.of("cantSpawn" + descriptor, "cantManipulate" + descriptor)),
                    "Wrong Carpet command hooks " + selectors);
        } else {
            for (String selector : selectors) {
                require(selector.matches("field_\\d+|method_\\d+(\\(.*)?"), "Wrong selector " + selector + " in " + name);
            }
        }
    }
}
