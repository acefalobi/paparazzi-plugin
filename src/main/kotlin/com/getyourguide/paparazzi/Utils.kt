package com.getyourguide.paparazzi

import com.getyourguide.paparazzi.service.Snapshot
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.CaretModel
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiType
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.parents
import com.intellij.util.concurrency.AppExecutorUtil
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.getContainingUFile
import org.jetbrains.uast.toUElement
import java.io.File
import java.util.concurrent.Callable

private const val PAPARAZZI_CLASS = "app.cash.paparazzi.Paparazzi"

internal fun VirtualFile.toSnapshots(project: Project, isFailure: Boolean): List<Snapshot> {
    val psiFile = PsiManager.getInstance(project).findFile(this) as? PsiClassOwner
    return if (psiFile != null) {
        val snapshots = if (isFailure) project.failureDiffSnapshots(this) else project.recordedSnapshots(this)
        psiFile.toSnapshots(snapshots, isFailure)
    } else emptyList()
}

internal fun Project.isToolWindowOpened(): Boolean {
    return ToolWindowManager.getInstance(this).getToolWindow(TOOL_WINDOW_ID)?.isVisible == true
}

internal fun PsiElement.containingMethod(): UMethod? {
    return this.parents(withSelf = false).toList().map { it.toUElement() }.find { it is UMethod } as? UMethod
}

internal val FileEditor.caretModel: CaretModel?
    get() = (this as? TextEditor)?.editor?.caretModel

internal fun VirtualFile.psiElement(project: Project, offset: Int): PsiElement? {
    val psiFile = PsiManager.getInstance(project).findFile(this)
    return psiFile?.findElementAt(offset)
}

internal fun PsiElement.file(): VirtualFile? = containingFile.virtualFile

internal fun VirtualFile.methods(project: Project): List<String> {
    val psiClassOwner = PsiManager.getInstance(project).findFile(this) as? PsiClassOwner
    return psiClassOwner?.methods() ?: emptyList()
}

internal fun Project.modulePath(file: VirtualFile): String? {
    return basePath?.let { projectPath ->
            val relativePath = FileUtil.getRelativePath(projectPath, file.path, File.separatorChar)
            val moduleName = relativePath?.split(File.separator)?.firstOrNull()
            if (moduleName != null) projectPath + File.separator + moduleName else null
        }
}

internal inline fun <reified T> nonBlocking(crossinline asyncAction: () -> T, crossinline uiThreadAction: (T) -> Unit) {
    ReadAction.nonBlocking(Callable {
        asyncAction()
    }).finishOnUiThread(ModalityState.defaultModalityState()) { T ->
        uiThreadAction(T)
    }.submit(AppExecutorUtil.getAppExecutorService())
}

/**
 * A class is a Paparazzi test class if it (or a superclass) imports Paparazzi, or if it declares or inherits a
 * field of type Paparazzi, e.g. a rule created by a shared factory: `@get:Rule val paparazzi = MyPaparazzi.create()`.
 */
internal fun UClass.isPaparazziClass(): Boolean = javaPsi.isPaparazziClass()

private fun PsiClass.isPaparazziClass(): Boolean = CachedValuesManager.getCachedValue(this) {
    CachedValueProvider.Result.create(computeIsPaparazziClass(), PsiModificationTracker.getInstance(project))
}

private fun PsiClass.computeIsPaparazziClass(): Boolean {
    if (hasPaparazziImport() || supers.any { it.hasPaparazziImport() }) return true
    return allFields.any { it.type.isPaparazzi() }
}

private fun PsiClass.hasPaparazziImport(): Boolean = (toUElement() as? UClass)?.hasImport(PAPARAZZI_CLASS) == true

private fun PsiType.isPaparazzi(): Boolean =
    canonicalText == PAPARAZZI_CLASS || InheritanceUtil.isInheritor(this, PAPARAZZI_CLASS)

internal fun UClass.hasImport(packageName: String): Boolean {
    val uFile = getContainingUFile()
    return uFile?.imports?.find { it.asSourceString().contains(packageName) } != null
}

internal fun PsiElement.containingUClass(): UClass? {
    return (parents(withSelf = false).toList().map { it.toUElement() }.find { it is UClass } as? UClass)
}

private fun PsiClassOwner.toSnapshots(snapshots: List<VirtualFile>, isFailure: Boolean): List<Snapshot> {
    val prefix = if (isFailure) "delta-" else ""
    return classes().flatMap { psiClass ->
        val name = "$prefix${packageName}_${psiClass.name}"
        snapshots.filter { it.name.startsWith(name) }.map {
            Snapshot(it, it.snapshotName(name))
        }
    }
}

private fun PsiClassOwner.classes(): List<PsiClass> {
    var allClasses = classes.toList()
    if (classes.isEmpty()) {
        allClasses = (this.toUElement() as? UFile)?.classes?.map { it.javaPsi } ?: emptyList()
    }
    return allClasses
}

private fun PsiClassOwner.methods(): List<String> {
    return classes().flatMap { psiClass ->
        psiClass.methods.map { it.name }
    }
}

private fun VirtualFile.snapshotName(qualifiedTestName: String): String {
    return nameWithoutExtension.substringAfter(qualifiedTestName + "_")
}

private fun Project.recordedSnapshots(file: VirtualFile): List<VirtualFile> {
    val modulePath = modulePath(file)
    return if (modulePath != null) {
        LocalFileSystem.getInstance().findFileByPath(modulePath)?.findChild("src")?.findChild("test")
    } else {
        ModuleUtilCore.findModuleForFile(file, this)?.rootManager?.contentRoots?.find { it.name == "test" }
    }?.findChild("snapshots")?.findChild("images")?.children?.toList() ?: emptyList()
}

private fun Project.failureDiffSnapshots(file: VirtualFile): List<VirtualFile> {
    val modulePath = modulePath(file)
    val projectPath = basePath
    return if (modulePath != null) {
        LocalFileSystem.getInstance().findFileByPath(modulePath)?.findChild("out")
            ?.findChild("failures")?.children?.toList() ?: emptyList()
    } else if (projectPath != null) {
        LocalFileSystem.getInstance().findFileByPath(projectPath)?.children?.flatMap {
            it.findChild("out")?.findChild("failures")?.children?.toList() ?: emptyList()
        } ?: emptyList()
    } else emptyList()
}
