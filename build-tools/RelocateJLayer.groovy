import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Build-only post-reobfuscation relocation of the JLayer namespace and its references. */
class JLayerRelocator {
    private static final String OLD_INTERNAL = 'javazoom/jl'
    private static final String NEW_INTERNAL = 'com/minesystem/internal/jlayer'
    private static final String OLD_DOTTED = 'javazoom.jl'
    private static final String NEW_DOTTED = 'com.minesystem.internal.jlayer'
    private static final String OLD_PATH = OLD_INTERNAL + '/'
    private static final String NEW_PATH = NEW_INTERNAL + '/'

    private static final Remapper REMAPPER = new Remapper() {
        @Override
        String map(String internalName) {
            if (internalName == OLD_INTERNAL || internalName.startsWith(OLD_PATH)) {
                return NEW_INTERNAL + internalName.substring(OLD_INTERNAL.length())
            }
            return internalName
        }

        @Override
        Object mapValue(Object value) {
            if (value instanceof String) return relocateText((String) value)
            return super.mapValue(value)
        }
    }

    /** Rewrites the finalized jar in-place using a sibling temporary file; returns JLayer class count. */
    static int relocate(File jar) {
        if (jar == null || !jar.isFile()) {
            throw new IllegalArgumentException("Expected finalized mod jar: ${jar}")
        }

        def temporary = Files.createTempFile(jar.parentFile.toPath(), jar.name + '.', '.relocating')
        boolean changed = false
        int relocatedClasses = 0
        Set<String> outputNames = new HashSet<>()
        ZipFile input = null
        ZipOutputStream output = null

        try {
            input = new ZipFile(jar)
            output = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))
            def entries = input.entries()
            while (entries.hasMoreElements()) {
                ZipEntry source = entries.nextElement()
                String outputName = relocatePath(source.name)
                if (!outputNames.add(outputName)) {
                    throw new IOException("JLayer relocation would create duplicate jar entry: ${outputName}")
                }

                ZipEntry target = new ZipEntry(outputName)
                if (source.time >= 0) target.time = source.time
                if (source.comment != null) target.comment = source.comment
                output.putNextEntry(target)

                if (!source.directory) {
                    byte[] bytes = input.getInputStream(source).withCloseable { it.readAllBytes() }
                    if (source.name.endsWith('.class') && containsPackageReference(bytes)) {
                        ClassReader reader = new ClassReader(bytes)
                        ClassWriter writer = new ClassWriter(0)
                        reader.accept(new ClassRemapper(writer, REMAPPER), 0)
                        bytes = writer.toByteArray()
                        changed = true
                        if (source.name.startsWith(OLD_PATH)) relocatedClasses++
                    } else if (outputName != source.name) {
                        changed = true
                    }
                    output.write(bytes)
                } else if (outputName != source.name) {
                    changed = true
                }
                output.closeEntry()
            }
            output.close()
            output = null
            input.close()
            input = null
        } catch (Throwable failure) {
            try { output?.close() } catch (Throwable closeFailure) { failure.addSuppressed(closeFailure) }
            try { input?.close() } catch (Throwable closeFailure) { failure.addSuppressed(closeFailure) }
            Files.deleteIfExists(temporary)
            throw failure
        }

        if (!changed) {
            Files.deleteIfExists(temporary)
            return 0
        }

        try {
            Files.move(temporary, jar.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temporary, jar.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        return relocatedClasses
    }

    private static boolean containsPackageReference(byte[] bytes) {
        // Package names are ASCII in class-file constant-pool UTF-8 entries, including reflective literals.
        String constants = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1)
        return constants.contains(OLD_PATH) || constants.contains(OLD_DOTTED) || constants.contains(OLD_INTERNAL + ';')
    }

    private static String relocatePath(String path) {
        if (path == OLD_INTERNAL) return NEW_INTERNAL
        if (path.startsWith(OLD_PATH)) return NEW_PATH + path.substring(OLD_PATH.length())
        return path
    }

    private static String relocateText(String text) {
        String result = text.replace(OLD_PATH, NEW_PATH).replace(OLD_DOTTED + '.', NEW_DOTTED + '.')
        if (result == OLD_INTERNAL) return NEW_INTERNAL
        if (result == OLD_DOTTED) return NEW_DOTTED
        return result
    }
}
