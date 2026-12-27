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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.IgnoreEmptyDirectories;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/**
 * The game jar: every class compiled from {@code game/src/}. Checks, before writing it:
 * <ul>
 * <li>every top-level class of Loom's vanilla jars is recompiled, or kept (listed in
 * {@code patches/not-recompiled.txt}); nothing is new (new classes have no jar to go to yet);</li>
 * <li>a kept class is not patched, and every game class, field and method a kept class refers to
 * still exists in the result (the link check). A kept class keeps Mojang's bytecode, which was compiled
 * against the unpatched game.</li>
 * </ul>
 * Writes the jar's SHA-256 beside it: Loom's jar processor is configured from that file.
 */
@CacheableTask
public abstract class GameJarTask extends DefaultTask {
	static final String NOT_RECOMPILED = "not-recompiled.txt";

	/** The compiled game: one folder per compile pass (common, clientOnly). */
	@InputFiles
	@PathSensitive(PathSensitivity.RELATIVE)
	@IgnoreEmptyDirectories
	public abstract ConfigurableFileCollection getClassesDirs();

	@InputDirectory
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract DirectoryProperty getBaseJarsDir();

	@InputFiles
	@PathSensitive(PathSensitivity.RELATIVE)
	@IgnoreEmptyDirectories
	public abstract DirectoryProperty getPatchesDir();

	@OutputFile
	public abstract RegularFileProperty getGameJar();

	@OutputFile
	public abstract RegularFileProperty getShaFile();

	@OutputFile
	public abstract RegularFileProperty getReport();

	@TaskAction
	public void build() {
		Path baseJars = getBaseJarsDir().get().getAsFile().toPath();
		Path patches = getPatchesDir().get().getAsFile().toPath();

		// top-level class -> env ("common" / "clientOnly"), and every vanilla class file
		Map<String, String> envOf = new HashMap<>();
		SortedMap<String, byte[]> vanilla = new TreeMap<>();
		for (String jarName : GameFiles.listFiles(baseJars, ".jar")) {
			String env = jarName.substring(0, jarName.length() - ".jar".length());
			SortedMap<String, byte[]> jarClasses = GameFiles.readClasses(baseJars.resolve(jarName));
			for (String entry : jarClasses.keySet()) {
				String previous = envOf.put(GameFiles.topLevel(entry), env);
				if (previous != null && !previous.equals(env)) {
					throw new GradleException(entry + " is in both " + previous + " and " + env);
				}
			}
			vanilla.putAll(jarClasses);
		}

		SortedMap<String, byte[]> compiled = new TreeMap<>();
		for (java.io.File dir : getClassesDirs().getFiles()) {
			Path classes = dir.toPath();
			for (String rel : GameFiles.listFiles(classes, ".class")) {
				try {
					if (compiled.put(rel, Files.readAllBytes(classes.resolve(rel))) != null) {
						throw new GradleException("compiled twice: " + rel);
					}
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			}
		}
		Set<String> compiledTop = new TreeSet<>();
		compiled.keySet().forEach(e -> compiledTop.add(GameFiles.topLevel(e)));

		Set<String> kept = new TreeSet<>();
		for (String source : GameFiles.readList(patches.resolve(NOT_RECOMPILED))) {
			kept.add(GameFiles.topLevelOfSource(source));
		}
		Set<String> patched = new TreeSet<>();
		for (String rel : GameFiles.listFiles(patches, ApplyGamePatchesTask.PATCH_SUFFIX)) {
			patched.add(GameFiles.topLevelOfSource(rel.substring(0, rel.length() - ApplyGamePatchesTask.PATCH_SUFFIX.length())));
		}

		List<String> problems = new ArrayList<>();
		for (String top : compiledTop) {
			if (!envOf.containsKey(top)) {
				problems.add("new class (not in Loom's jars; not supported yet): " + top);
			}
			if (kept.contains(top)) {
				problems.add("listed in " + NOT_RECOMPILED + " but compiled: " + top);
			}
		}
		for (String top : kept) {
			if (!envOf.containsKey(top)) {
				problems.add(NOT_RECOMPILED + " names a class Loom's jars do not have: " + top);
			}
			if (patched.contains(top)) {
				problems.add("kept from Mojang's jar but patched: " + top);
			}
		}
		Set<String> missing = new TreeSet<>(envOf.keySet());
		missing.removeAll(compiledTop);
		missing.removeAll(kept);
		for (String top : missing) {
			problems.add("neither recompiled nor listed in " + NOT_RECOMPILED + ": " + top);
		}
		if (!problems.isEmpty()) {
			throw new GradleException("game jar: " + problems.size() + " problem(s):\n  " + String.join("\n  ", problems.subList(0, Math.min(40, problems.size()))));
		}

		List<String> linkProblems = kept.isEmpty() ? List.of() : linkCheck(vanilla, compiled, kept);
		if (!linkProblems.isEmpty()) {
			throw new GradleException("link check: kept classes refer to " + linkProblems.size() + " thing(s) the recompiled game no longer has:\n  "
					+ String.join("\n  ", linkProblems.subList(0, Math.min(40, linkProblems.size()))));
		}

		Path jar = getGameJar().get().getAsFile().toPath();
		GameFiles.writeJar(jar, compiled);
		String sha = GameFiles.sha256(jar);
		GameFiles.writeString(getShaFile().get().getAsFile().toPath(), sha + "\n");

		StringBuilder report = new StringBuilder();
		report.append("game jar sha256=").append(sha).append('\n');
		report.append("recompiled top-level classes: ").append(compiledTop.size()).append(" (").append(compiled.size()).append(" class files)\n");
		report.append("kept from Mojang's jar: ").append(kept.size()).append('\n');
		kept.forEach(k -> report.append("  kept ").append(k).append('\n'));
		report.append("patched files: ").append(patched.size()).append('\n');
		GameFiles.writeString(getReport().get().getAsFile().toPath(), report.toString());
		getLogger().lifecycle("gameJar: {} classes recompiled, {} kept from Mojang's jar, {} patched files", compiledTop.size(), kept.size(), patched.size());
	}

	/** The kept classes' references to game classes and members, resolved against the result. */
	private static List<String> linkCheck(SortedMap<String, byte[]> vanilla, SortedMap<String, byte[]> compiled, Set<String> kept) {
		Map<String, Shape> result = new HashMap<>();
		Map<String, byte[]> keptClasses = new TreeMap<>();
		for (Map.Entry<String, byte[]> e : vanilla.entrySet()) {
			if (kept.contains(GameFiles.topLevel(e.getKey()))) {
				keptClasses.put(e.getKey(), e.getValue());
			}
		}
		for (Map.Entry<String, byte[]> e : compiled.entrySet()) {
			result.put(name(e.getKey()), Shape.of(e.getValue()));
		}
		for (Map.Entry<String, byte[]> e : keptClasses.entrySet()) {
			result.put(name(e.getKey()), Shape.of(e.getValue()));
		}
		Set<String> gameClasses = new HashSet<>();
		vanilla.keySet().forEach(e -> gameClasses.add(name(e)));

		Set<String> problems = new LinkedHashSet<>();
		for (Map.Entry<String, byte[]> e : keptClasses.entrySet()) {
			String from = name(e.getKey());
			ClassModel model = ClassFile.of().parse(e.getValue());
			for (PoolEntry entry : model.constantPool()) {
				if (entry instanceof MemberRefEntry ref) {
					String owner = ref.owner().asInternalName();
					if (owner.startsWith("[") || !gameClasses.contains(owner)) {
						continue;
					}
					String member = ref.name().stringValue() + ref.type().stringValue();
					boolean method = ref.tag() != PoolEntry.TAG_FIELDREF;
					if (!resolves(result, owner, member, method, new HashSet<>())) {
						problems.add(from + " -> " + owner + "." + member);
					}
				} else if (entry instanceof ClassEntry ref) {
					String owner = ref.asInternalName();
					if (!owner.startsWith("[") && gameClasses.contains(owner) && !result.containsKey(owner)) {
						problems.add(from + " -> class " + owner);
					}
				}
			}
		}
		return new ArrayList<>(problems);
	}

	private static boolean resolves(Map<String, Shape> classes, String owner, String member, boolean method, Set<String> seen) {
		if (!seen.add(owner)) {
			return false;
		}
		Shape shape = classes.get(owner);
		if (shape == null) {
			return true; // a library or JDK class: outside the game, unchanged by patches
		}
		if ((method ? shape.methods : shape.fields).contains(member)) {
			return true;
		}
		if (shape.superName != null && resolves(classes, shape.superName, member, method, seen)) {
			return true;
		}
		for (String iface : shape.interfaces) {
			if (resolves(classes, iface, member, method, seen)) {
				return true;
			}
		}
		return false;
	}

	private static String name(String entry) {
		return entry.substring(0, entry.length() - ".class".length());
	}

	/** What linking needs of a class: its supertypes and member names with descriptors. */
	record Shape(String superName, List<String> interfaces, Set<String> fields, Set<String> methods) {
		static Shape of(byte[] bytes) {
			ClassModel model = ClassFile.of().parse(bytes);
			Set<String> fields = new HashSet<>();
			for (FieldModel f : model.fields()) {
				fields.add(f.fieldName().stringValue() + f.fieldType().stringValue());
			}
			Set<String> methods = new HashSet<>();
			for (MethodModel m : model.methods()) {
				methods.add(m.methodName().stringValue() + m.methodType().stringValue());
			}
			List<String> interfaces = model.interfaces().stream().map(ClassEntry::asInternalName).toList();
			String superName = model.superclass().map(ClassEntry::asInternalName).orElse(null);
			return new Shape(superName, interfaces, fields, methods);
		}
	}
}
