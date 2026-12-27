/*
 * Copyright (c) 2026 Leander Kioutsoukis
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */

package io.github.leanderk007.deepworld.build;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * Compares Loom's Minecraft jars of this configuration (the patched game) with the jars the base was
 * decompiled from (vanilla, after Loom's processors), class by class: superclass, interfaces (a
 * duplicate is an error: the JVM refuses the class), class signature, access, fields and methods.
 * Lambda methods ({@code lambda$…}) are compared as a set per class: javac names them by position, so
 * recompiled code can name them differently. Lists every mixin (of the jars and class folders given)
 * that targets a class whose methods differ. Fails only on duplicate interfaces or missing classes.
 */
@DisableCachingByDefault(because = "a report")
public abstract class GameReportTask extends DefaultTask {
	@Internal
	public abstract ListProperty<String> getLoomJars();

	@Internal
	public abstract DirectoryProperty getBaseJarsDir();

	/** Mods whose mixins to look at: jars or class folders (the runtime classpath). */
	@InputFiles
	public abstract ConfigurableFileCollection getMods();

	@OutputFile
	public abstract RegularFileProperty getReport();

	@TaskAction
	public void report() {
		SortedMap<String, byte[]> vanilla = new TreeMap<>();
		for (String jar : GameFiles.listFiles(getBaseJarsDir().get().getAsFile().toPath(), ".jar")) {
			vanilla.putAll(GameFiles.readClasses(getBaseJarsDir().get().getAsFile().toPath().resolve(jar)));
		}
		SortedMap<String, byte[]> patched = new TreeMap<>();
		for (String jar : getLoomJars().get()) {
			patched.putAll(GameFiles.readClasses(Path.of(jar)));
		}

		List<String> fatal = new ArrayList<>();
		List<String> lines = new ArrayList<>();
		SortedMap<String, String> lambdaClasses = new TreeMap<>();
		Set<String> memberClasses = new TreeSet<>();
		int same = 0;
		for (String entry : vanilla.keySet()) {
			if (!patched.containsKey(entry)) {
				fatal.add("missing in the patched jars: " + entry);
			}
		}
		for (String entry : patched.keySet()) {
			if (!vanilla.containsKey(entry)) {
				lines.add("only in the patched jars: " + entry);
			}
		}
		for (Map.Entry<String, byte[]> e : vanilla.entrySet()) {
			byte[] other = patched.get(e.getKey());
			if (other == null) {
				continue;
			}
			String name = e.getKey().substring(0, e.getKey().length() - ".class".length());
			ClassModel a = ClassFile.of().parse(e.getValue());
			ClassModel b = ClassFile.of().parse(other);
			List<String> diffs = new ArrayList<>();
			List<String> ia = a.interfaces().stream().map(ClassEntry::asInternalName).toList();
			List<String> ib = b.interfaces().stream().map(ClassEntry::asInternalName).toList();
			if (new HashSet<>(ib).size() != ib.size()) {
				fatal.add("duplicate interface in " + name + ": " + ib);
			}
			if (!new HashSet<>(ia).equals(new HashSet<>(ib))) {
				diffs.add("interfaces " + ia + " -> " + ib);
			}
			if (!a.superclass().map(ClassEntry::asInternalName).equals(b.superclass().map(ClassEntry::asInternalName))) {
				diffs.add("superclass differs");
			}
			if (a.flags().flagsMask() != b.flags().flagsMask()) {
				diffs.add("class access " + a.flags().flagsMask() + " -> " + b.flags().flagsMask());
			}
			String sa = a.findAttribute(Attributes.signature()).map(s -> s.signature().stringValue()).orElse("");
			String sb = b.findAttribute(Attributes.signature()).map(s -> s.signature().stringValue()).orElse("");
			if (!sa.equals(sb)) {
				diffs.add("class signature " + sa + " -> " + sb);
			}
			Set<String> fa = fields(a);
			Set<String> fb = fields(b);
			addSetDiff(diffs, "field", fa, fb);
			Set<String> ma = methods(a, false);
			Set<String> mb = methods(b, false);
			addSetDiff(diffs, "method", ma, mb);
			Set<String> la = methods(a, true);
			Set<String> lb = methods(b, true);
			if (!la.equals(lb)) {
				Set<String> gone = new TreeSet<>(la);
				gone.removeAll(lb);
				Set<String> added = new TreeSet<>(lb);
				added.removeAll(la);
				lambdaClasses.put(name, la.size() + " -> " + lb.size() + " lambdas; vanilla only " + gone + "; recompiled only " + added);
			}
			if (!ma.equals(mb) || !fa.equals(fb)) {
				memberClasses.add(name);
			}
			if (diffs.isEmpty() && la.equals(lb)) {
				same++;
			} else if (!diffs.isEmpty()) {
				lines.add(name + ": " + String.join("; ", diffs));
			}
		}

		Map<String, List<String>> mixinsByTarget = mixinTargets();
		StringBuilder out = new StringBuilder();
		out.append("Patched game vs vanilla (after Loom's processors)\n");
		out.append("class files: vanilla ").append(vanilla.size()).append(", patched ").append(patched.size())
				.append("; same shape ").append(same).append('\n');
		out.append("fatal: ").append(fatal.size()).append('\n');
		fatal.forEach(f -> out.append("  ").append(f).append('\n'));
		out.append("\nclasses whose lambda methods differ: ").append(lambdaClasses.size()).append('\n');
		lambdaClasses.forEach((k, v) -> {
			out.append("  ").append(k).append(": ").append(v).append('\n');
			for (String mixin : mixinsByTarget.getOrDefault(k, List.of())) {
				out.append("      targeted by mixin ").append(mixin).append('\n');
			}
		});
		out.append("\nother differences (non-lambda): ").append(lines.size()).append('\n');
		lines.forEach(l -> out.append("  ").append(l).append('\n'));
		out.append("\nmixins targeting a class whose lambdas differ:\n");
		for (String k : lambdaClasses.keySet()) {
			for (String mixin : mixinsByTarget.getOrDefault(k, List.of())) {
				out.append("  ").append(k).append(" <- ").append(mixin).append('\n');
			}
		}
		out.append("\nmixins targeting a class whose other members differ:\n");
		for (String k : memberClasses) {
			for (String mixin : mixinsByTarget.getOrDefault(k, List.of())) {
				out.append("  ").append(k).append(" <- ").append(mixin).append('\n');
			}
		}
		GameFiles.writeString(getReport().get().getAsFile().toPath(), out.toString());
		getLogger().lifecycle("gameReport: {} class files, {} same shape, {} with other lambdas, {} other differences, {} fatal; see {}",
				vanilla.size(), same, lambdaClasses.size(), lines.size(), fatal.size(), getReport().get().getAsFile());
		if (!fatal.isEmpty()) {
			throw new GradleException("gameReport: " + fatal.size() + " fatal difference(s), e.g. " + fatal.getFirst());
		}
	}

	private static void addSetDiff(List<String> diffs, String kind, Set<String> a, Set<String> b) {
		Set<String> gone = new TreeSet<>(a);
		gone.removeAll(b);
		Set<String> added = new TreeSet<>(b);
		added.removeAll(a);
		if (!gone.isEmpty()) {
			diffs.add(kind + "s only in vanilla " + gone);
		}
		if (!added.isEmpty()) {
			diffs.add(kind + "s only recompiled " + added);
		}
	}

	private static Set<String> fields(ClassModel model) {
		Set<String> out = new TreeSet<>();
		for (FieldModel f : model.fields()) {
			out.add(f.flags().flagsMask() + " " + f.fieldName().stringValue() + " " + f.fieldType().stringValue());
		}
		return out;
	}

	/** Methods with access and descriptor; {@code lambdas}: only {@code lambda$…} methods, else all others. */
	private static Set<String> methods(ClassModel model, boolean lambdas) {
		Set<String> out = new TreeSet<>();
		for (MethodModel m : model.methods()) {
			String name = m.methodName().stringValue();
			if (name.startsWith("lambda$") == lambdas) {
				out.add((lambdas ? "" : m.flags().flagsMask() + " ") + name + m.methodType().stringValue());
			}
		}
		return out;
	}

	private static final Pattern CONFIG_NAME = Pattern.compile("\"([^\"]+\\.json)\"");
	private static final Pattern PACKAGE = Pattern.compile("\"package\"\\s*:\\s*\"([^\"]+)\"");
	private static final Pattern LIST = Pattern.compile("\"(mixins|client|server)\"\\s*:\\s*\\[([^\\]]*)\\]");
	private static final Pattern STRING = Pattern.compile("\"([^\"]+)\"");

	/** Target class (internal name) → the mixins that name it, from every mixin config of the mods. */
	private Map<String, List<String>> mixinTargets() {
		Map<String, List<String>> out = new TreeMap<>();
		List<Path> folders = new ArrayList<>();
		List<Path> mods = new ArrayList<>();
		for (File mod : getMods().getFiles()) {
			if (mod.isDirectory()) {
				folders.add(mod.toPath());
			} else if (mod.isFile() && mod.getName().endsWith(".jar")) {
				mods.add(mod.toPath());
			}
		}
		List<Object> sources = new ArrayList<>(mods);
		if (!folders.isEmpty()) {
			sources.add(folders);
		}
		for (Object mod : sources) {
			String modName = mod instanceof Path p ? p.getFileName().toString() : "this project";
			try (Source source = mod instanceof Path p ? Source.open(p) : Source.folders(folders)) {
				String fmj = source.text("fabric.mod.json");
				if (fmj == null) {
					continue;
				}
				int at = fmj.indexOf("\"mixins\"");
				if (at < 0) {
					continue;
				}
				String tail = fmj.substring(at, fmj.indexOf(']', at) + 1);
				Matcher configs = CONFIG_NAME.matcher(tail);
				while (configs.find()) {
					String config = source.text(configs.group(1));
					if (config == null) {
						continue;
					}
					Matcher pkg = PACKAGE.matcher(config);
					if (!pkg.find()) {
						continue;
					}
					String packagePath = pkg.group(1).replace('.', '/');
					Matcher lists = LIST.matcher(config);
					while (lists.find()) {
						Matcher names = STRING.matcher(lists.group(2));
						while (names.find()) {
							String mixin = packagePath + "/" + names.group(1).replace('.', '/');
							byte[] bytes = source.bytes(mixin + ".class");
							if (bytes == null) {
								continue;
							}
							for (String target : targets(bytes)) {
								out.computeIfAbsent(target, k -> new ArrayList<>()).add(mixin.replace('/', '.') + " (" + modName + ")");
							}
						}
					}
				}
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
		return out;
	}

	/** The classes a mixin's {@code @Mixin} names, by {@code value} (classes) or {@code targets} (strings). */
	private static List<String> targets(byte[] mixinClass) {
		List<String> out = new ArrayList<>();
		ClassModel model = ClassFile.of().parse(mixinClass);
		List<Annotation> annotations = new ArrayList<>();
		model.findAttribute(Attributes.runtimeInvisibleAnnotations()).ifPresent(a -> annotations.addAll(a.annotations()));
		model.findAttribute(Attributes.runtimeVisibleAnnotations()).ifPresent(a -> annotations.addAll(a.annotations()));
		for (Annotation annotation : annotations) {
			if (!annotation.className().stringValue().equals("Lorg/spongepowered/asm/mixin/Mixin;")) {
				continue;
			}
			for (AnnotationElement element : annotation.elements()) {
				if (element.value() instanceof AnnotationValue.OfArray array) {
					for (AnnotationValue v : array.values()) {
						if (v instanceof AnnotationValue.OfClass c) {
							String desc = c.className().stringValue();
							out.add(desc.substring(1, desc.length() - 1));
						} else if (v instanceof AnnotationValue.OfString s) {
							out.add(s.stringValue().replace('.', '/'));
						}
					}
				}
			}
		}
		return out;
	}

	/** A jar or a class folder. */
	private interface Source extends AutoCloseable {
		byte[] bytes(String path) throws IOException;

		default String text(String path) throws IOException {
			byte[] b = bytes(path);
			return b == null ? null : new String(b, StandardCharsets.UTF_8);
		}

		@Override
		void close() throws IOException;

		static Source folders(List<Path> folders) {
			return new Source() {
				@Override
				public byte[] bytes(String rel) throws IOException {
					for (Path folder : folders) {
						Path p = folder.resolve(rel);
						if (Files.exists(p)) {
							return Files.readAllBytes(p);
						}
					}
					return null;
				}

				@Override
				public void close() {
				}
			};
		}

		static Source open(Path path) throws IOException {
			ZipFile zip = new ZipFile(path.toFile());
			return new Source() {
				@Override
				public byte[] bytes(String rel) throws IOException {
					ZipEntry entry = zip.getEntry(rel);
					if (entry == null) {
						return null;
					}
					try (InputStream in = zip.getInputStream(entry)) {
						return in.readAllBytes();
					}
				}

				@Override
				public void close() throws IOException {
					zip.close();
				}
			};
		}
	}
}
