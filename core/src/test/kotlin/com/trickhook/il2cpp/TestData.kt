package com.trickhook.il2cpp

import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler
import org.opentest4j.TestAbortedException
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.NoSuchFileException

/**
 * Onde ficam os arquivos reais (libil2cpp.so, global-metadata.dat e os dumps de
 * referencia do Free Fire) que os testes byte a byte comparam.
 *
 * Por padrao e a pasta da maquina do autor. Em outra maquina, aponte com
 * `-Pil2cpp.fixtures=/caminho` (repassado como propriedade do sistema pelo
 * build) ou com a variavel de ambiente `IL2CPP_FIXTURES`.
 */
object TestData {
    val root: String = (System.getProperty("il2cpp.fixtures") ?: System.getenv("IL2CPP_FIXTURES")
        ?: "C:/Users/danie/Desktop/dump").trimEnd('/', '\\')

    fun path(relative: String): String = "$root/$relative"

    val available: Boolean get() = File(root).isDirectory
}

/**
 * Transforma "arquivo de teste nao existe" em teste pulado, em vez de 48 falhas que
 * escondem as falhas de verdade. Registrado automaticamente via
 * META-INF/services (junit.jupiter.extensions.autodetection.enabled no build).
 */
class MissingFixtureHandler : TestExecutionExceptionHandler {
    override fun handleTestExecutionException(context: ExtensionContext, throwable: Throwable) {
        if (!TestData.available && isMissingFixture(throwable)) {
            throw TestAbortedException("dados de teste ausentes em ${TestData.root}", throwable)
        }
        throw throwable
    }

    private fun isMissingFixture(throwable: Throwable): Boolean {
        var current: Throwable? = throwable
        var depth = 0
        while (current != null && depth++ < 8) {
            if (current is FileNotFoundException || current is NoSuchFileException) return true
            if (current.message?.contains(TestData.root) == true) return true
            current = current.cause
        }
        return false
    }
}
