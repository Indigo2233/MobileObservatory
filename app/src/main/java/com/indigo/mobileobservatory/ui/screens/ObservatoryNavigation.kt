package com.indigo.mobileobservatory.ui.screens

/** Only workspaces are roots. Switching them never builds a history of tabs. */
enum class ObservatoryWorkspace { STAR_MAP, CAPTURE, MEDIA, EQUIPMENT, TOOLS }

private const val RESUME_SKY_GUIDE_FROM_CAPTURE = "resume-sky-guide-from-capture"
private const val CATALOG_GUIDE = "catalog-guide:"

enum class ObservatoryDestination {
    SETTINGS, PREPARATION, POINTING_SETUP, AUXILIARY_CALIBRATION, TARGETS, PUSH_TO, PUSH_TO_AUXILIARY, PHONE_DEBUG,
    PLATE_SOLVE, SOLVED_FRAMING, POLAR_ALIGNMENT, GUIDE, STACK, PLAYER, SEQUENCE, SOLAR_SCAN,
    WORKSPACE_ROOT
}

data class ObservatoryPage(val id: Int, val destination: ObservatoryDestination,
                           val argument: String? = null, val category: String? = null)

/** Navigation has no device side effects. A Back gesture only commits when completed. */
data class ObservatoryNavigation(
    val workspace: ObservatoryWorkspace = ObservatoryWorkspace.CAPTURE,
    val pages: List<ObservatoryPage> = emptyList(),
    val nextId: Int = 1,
    val suspendedPages: Map<ObservatoryWorkspace, List<ObservatoryPage>> = emptyMap()
) {
    val current: ObservatoryDestination? get() = pages.lastOrNull()?.destination?.takeUnless {
        it == ObservatoryDestination.WORKSPACE_ROOT
    }
    val canGoBack: Boolean get() = pages.isNotEmpty() || workspace != ObservatoryWorkspace.CAPTURE

    val workspaceStacks get() = suspendedPages + (workspace to pages)
    val allPages get() = workspaceStacks.values.flatten()

    fun select(workspace: ObservatoryWorkspace): ObservatoryNavigation = if (workspace == this.workspace) this else
        copy(workspace = workspace, pages = suspendedPages[workspace].orEmpty(),
            suspendedPages = (suspendedPages + (this.workspace to pages)) - workspace)

    /** Show the requested root without removing a task already open in that workspace. */
    fun visitRoot(destination: ObservatoryWorkspace): ObservatoryNavigation {
        if (destination == workspace && current == null) return this
        val selected = select(destination)
        return selected.copy(pages = selected.pages +
            ObservatoryPage(nextId, ObservatoryDestination.WORKSPACE_ROOT, category = workspace.name),
            nextId = nextId + 1)
    }

    fun open(destination: ObservatoryDestination, argument: String? = null, category: String? = null): ObservatoryNavigation {
        if (destination == ObservatoryDestination.PUSH_TO && workspace == ObservatoryWorkspace.CAPTURE && current == null) {
            val sky = select(ObservatoryWorkspace.STAR_MAP)
            val existing = sky.pages.asReversed().takeWhile { it.destination != ObservatoryDestination.WORKSPACE_ROOT }
                .firstOrNull { it.destination == ObservatoryDestination.PUSH_TO ||
                    it.destination == ObservatoryDestination.PUSH_TO_AUXILIARY }
            // Resume the same target and any in-progress alignment above it.
            return if (existing == null) sky.open(destination, category = workspace.name)
            else sky.copy(pages = sky.pages.map {
                if (it.id != existing.id || it.category == workspace.name ||
                    it.category?.startsWith(RESUME_SKY_GUIDE_FROM_CAPTURE) == true) it
                else it.copy(category = RESUME_SKY_GUIDE_FROM_CAPTURE + it.category?.let { origin -> ":$origin" }.orEmpty())
            })
        }
        // Each stack mode has one coordinator/task. Reopening it must not create an
        // older-looking screen backed by a newer source. Global tools also reuse their page.
        val calibrationAliases = setOf(ObservatoryDestination.POINTING_SETUP, ObservatoryDestination.AUXILIARY_CALIBRATION)
        val sharedCalibration = destination in calibrationAliases
        if (sharedCalibration || destination in setOf(ObservatoryDestination.STACK, ObservatoryDestination.SETTINGS,
                ObservatoryDestination.GUIDE, ObservatoryDestination.POLAR_ALIGNMENT,
                ObservatoryDestination.SOLAR_SCAN)) {
            workspaceStacks.forEach { (owner, stack) ->
                val existing = stack.indexOfLast { if (sharedCalibration) it.destination in calibrationAliases
                    else it.destination == destination && it.argument == argument }
                if (existing >= 0) {
                    val retained = stack.take(existing + 1)
                    val pages = if (destination == ObservatoryDestination.SOLAR_SCAN && category != null) {
                        retained.dropLast(1) + retained.last().copy(category = category)
                    } else retained
                    return select(owner).copy(pages = pages)
                }
            }
        }
        return if (current == destination && pages.lastOrNull()?.argument == argument && pages.lastOrNull()?.category == category) this
        else copy(pages = pages + ObservatoryPage(nextId, destination, argument, category), nextId = nextId + 1)
    }

    /** An explicitly picked object gets its own guide, even if a different guide is suspended. */
    fun guideCatalogTarget(id: String): ObservatoryNavigation {
        val sky = select(ObservatoryWorkspace.STAR_MAP)
        val page = ObservatoryPage(nextId, ObservatoryDestination.PUSH_TO, CATALOG_GUIDE + id, workspace.name)
        return sky.copy(pages = sky.pages + page, nextId = nextId + 1)
    }

    fun viewSolvedFraming(): ObservatoryNavigation {
        val sky = select(ObservatoryWorkspace.STAR_MAP)
        val existing = sky.pages.indexOfLast { it.destination == ObservatoryDestination.SOLVED_FRAMING }
        val base = if (existing >= 0) sky.copy(pages = sky.pages.take(existing)) else sky
        return base.open(ObservatoryDestination.SOLVED_FRAMING, category = workspace.name)
    }

    fun returnFromSolvedFramingToPreview(): ObservatoryNavigation {
        if (current != ObservatoryDestination.SOLVED_FRAMING) return this
        return copy(pages = pages.dropLast(1)).select(ObservatoryWorkspace.CAPTURE).copy(pages = emptyList())
    }

    fun back(): ObservatoryNavigation = when {
        pages.lastOrNull()?.category?.startsWith(RESUME_SKY_GUIDE_FROM_CAPTURE) == true -> {
            val origin = pages.last().category?.substringAfter(':', "")?.ifEmpty { null }
            copy(pages = pages.dropLast(1) + pages.last().copy(category = origin)).select(ObservatoryWorkspace.CAPTURE)
        }
        pages.lastOrNull()?.destination == ObservatoryDestination.WORKSPACE_ROOT ||
            (current == ObservatoryDestination.PUSH_TO && pages.last().argument?.startsWith(CATALOG_GUIDE) == true) ->
            copy(pages = pages.dropLast(1)).select(ObservatoryWorkspace.entries.firstOrNull {
                it.name == pages.last().category
            } ?: workspace)
        (current == ObservatoryDestination.PUSH_TO || current == ObservatoryDestination.PUSH_TO_AUXILIARY) &&
            pages.last().category == ObservatoryWorkspace.CAPTURE.name ->
            copy(pages = pages.dropLast(1)).select(ObservatoryWorkspace.CAPTURE)
        current == ObservatoryDestination.SOLVED_FRAMING -> {
            val origin = ObservatoryWorkspace.entries.firstOrNull { it.name == pages.last().category } ?: workspace
            copy(pages = pages.dropLast(1)).select(origin)
        }
        pages.isNotEmpty() -> copy(pages = pages.dropLast(1))
        workspace != ObservatoryWorkspace.CAPTURE -> select(ObservatoryWorkspace.CAPTURE)
        else -> this
    }

    fun save(): List<String> = listOf("workspace-stacks-v2", workspace.name, nextId.toString()) +
        ObservatoryWorkspace.entries.filter { it in workspaceStacks }.flatMap { owner ->
            val stack = workspaceStacks.getValue(owner)
            listOf(owner.name, stack.size.toString()) + stack.flatMap {
                listOf(it.id.toString(), it.destination.name, it.argument.orEmpty(), it.category.orEmpty())
            }
        }

    companion object {
        fun restore(values: List<String>): ObservatoryNavigation = runCatching {
            fun page(fields: List<String>) = ObservatoryPage(fields[0].toInt(), ObservatoryDestination.valueOf(fields[1]),
                fields[2].ifEmpty { null }, fields[3].ifEmpty { null })
            val restored = if (values.firstOrNull() == "workspace-stacks-v2") {
                val owner = ObservatoryWorkspace.valueOf(values[1]); val next = values[2].toInt()
                val stacks = linkedMapOf<ObservatoryWorkspace, List<ObservatoryPage>>()
                var index = 3
                while (index < values.size) {
                    val workspace = ObservatoryWorkspace.valueOf(values[index++]); require(workspace !in stacks)
                    val count = values[index++].toInt(); require(count in 0..64 && index + count * 4 <= values.size)
                    stacks[workspace] = values.subList(index, index + count * 4).chunked(4).map(::page)
                    index += count * 4
                }
                require(owner in stacks)
                ObservatoryNavigation(owner, stacks.getValue(owner), next, stacks - owner)
            } else {
                require(values.size >= 2 && (values.size - 2) % 4 == 0)
                ObservatoryNavigation(ObservatoryWorkspace.valueOf(values[0]), values.drop(2).chunked(4).map(::page), values[1].toInt())
            }
            require(restored.allPages.size <= 256 && restored.allPages.all { it.id > 0 } &&
                restored.allPages.map { it.id }.toSet().size == restored.allPages.size &&
                restored.allPages.filter { it.destination == ObservatoryDestination.WORKSPACE_ROOT }
                    .all { marker -> ObservatoryWorkspace.entries.any { it.name == marker.category } } &&
                restored.nextId > (restored.allPages.maxOfOrNull { it.id } ?: 0))
            restored
        }.getOrDefault(ObservatoryNavigation())
    }
}
