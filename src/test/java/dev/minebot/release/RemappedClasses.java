package dev.minebot.release;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import static dev.minebot.release.DistributionVerifier.require;
import static java.lang.classfile.AnnotationElement.*;
import static java.lang.constant.ConstantDescs.CD_void;

/** A named jar with a forged manifest must fail even if both remaps were misconfigured. */
final class RemappedClasses {
    private static final Pattern GAME_TYPE = Pattern.compile("net[./]minecraft[./]([\\w$./]+)");
    private static final Pattern INTERMEDIARY = Pattern.compile("(class_\\d+|server/MinecraftServer)(\\$(class_)?\\d+)*");
    private static final Pattern TARGET = Pattern.compile("^Lnet/minecraft/[^;]+;([\\w$]+)([:(])");
    private static final String COMMAND_GUARD = "dev/minebot/mixin/PlayerCommandGuard.class";
    private static final ClassDesc AT = ClassDesc.of("org.spongepowered.asm.mixin.injection.At");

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
                boolean field = target.group(2).equals(":");
                require(target.group(1).matches(field ? "field_\\d+" : "method_\\d+"),
                        "Named @At target " + text + " in " + name);
                checkDescriptor(name, text.stringValue().substring(field ? target.end() : target.start(2)), field);
            }
        }
        if (name.startsWith("dev/minebot/mixin/") && !name.contains("$")) checkMixin(name, model);
    }

    private static void checkDescriptor(String name, String descriptor, boolean field) {
        try {
            if (field) {
                require(!ClassDesc.ofDescriptor(descriptor).equals(CD_void), "Void field in " + name);
            } else {
                MethodTypeDesc.ofDescriptor(descriptor);
            }
        } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) {
            throw new IllegalStateException("Invalid descriptor " + descriptor + " in " + name, invalid);
        }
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
                            int start = selector.indexOf('(');
                            String methodName = start < 0 ? selector : selector.substring(0, start);
                            require(name.equals(COMMAND_GUARD) || methodName.matches("method_\\d+"),
                                    "Wrong method selector " + selector + " in " + name);
                            if (start >= 0) checkDescriptor(name, selector.substring(start), false);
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
        } else if (name.equals(COMMAND_GUARD)) {
            String descriptor = "(Lcom/mojang/brigadier/context/CommandContext;)Z";
            require(selectors.equals(Set.of("cantSpawn" + descriptor, "cantManipulate" + descriptor)),
                    "Wrong Carpet command hooks " + selectors);
        } else if (name.equals("dev/minebot/mixin/IntegratedPermissionsHook.class")) {
            checkPermissionHook(model, "net.minecraft.server.MinecraftServer",
                    "(Lnet/minecraft/class_11560;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V",
                    Annotation.of(ClassDesc.of("org.spongepowered.asm.mixin.injection.Inject"),
                            ofArray("method", AnnotationValue.ofString("method_3835(Lnet/minecraft/class_11560;)Lnet/minecraft/class_12086;")),
                            ofArray("at", AnnotationValue.ofAnnotation(Annotation.of(AT, ofString("value", "HEAD")))),
                            ofBoolean("cancellable", true)));
        } else if (name.equals("dev/minebot/mixin/LanCommandGrantHook.class")) {
            checkPermissionHook(model, "net.minecraft.class_3324", "(ZLnet/minecraft/class_11560;)Z",
                    Annotation.of(ClassDesc.of("com.llamalad7.mixinextras.injector.ModifyExpressionValue"),
                            ofArray("method", AnnotationValue.ofString("method_14569(Lnet/minecraft/class_11560;)Z")),
                            ofArray("at", AnnotationValue.ofAnnotation(Annotation.of(AT,
                                    ofString("value", "FIELD"), ofString("target", "Lnet/minecraft/class_3324;field_14350:Z"),
                                    ofInt("opcode", Opcode.GETFIELD.bytecode()))))));
        }
    }

    // In 1.21.11 the permission lookup and the blanket LAN grant live in two different classes.
    private static void checkPermissionHook(ClassModel model, String owner, String handler, Annotation injection) {
        var mixin = Annotation.of(ClassDesc.of("org.spongepowered.asm.mixin.Mixin"),
                ofArray("value", AnnotationValue.ofClass(ClassDesc.of(owner))));
        var handlers = model.methods().stream()
                .filter(m -> m.findAttribute(Attributes.runtimeVisibleAnnotations()).isPresent()).toList();
        require(model.findAttribute(Attributes.runtimeInvisibleAnnotations()).orElseThrow().annotations().equals(List.of(mixin))
                && handlers.size() == 1 && handlers.getFirst().methodType().equalsString(handler)
                && handlers.getFirst().findAttribute(Attributes.runtimeVisibleAnnotations()).orElseThrow()
                        .annotations().equals(List.of(injection)), "Wrong permission hook for " + owner);
    }
}
