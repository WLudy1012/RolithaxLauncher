package com.wludy.rolithax.launcher.data.resources

import com.wludy.rolithax.launcher.data.resources.ResourceIssue.Severity.BLOCKING
import com.wludy.rolithax.launcher.data.resources.ResourceIssue.Severity.INFO
import com.wludy.rolithax.launcher.data.resources.ResourceIssue.Severity.WARNING
import kotlinx.coroutines.CancellationException

/**
 * [ResourceResolver] 所需的只读资源目录。实现可以访问网络或缓存；
 * 同一解析周期内的重复查询由解析器缓存，不会重复请求。
 */
interface ResourceCatalog {
    suspend fun project(providerId: String, projectId: String): ResourceProject?

    /** 带上下文类型提示的详情查询；多类型项目（mod+plugin）可据此保留正确安装分类。 */
    suspend fun project(providerId: String, projectId: String, typeHint: String?): ResourceProject? =
        project(providerId, projectId)

    suspend fun versions(providerId: String, project: ResourceProject, filter: ResourceFilter): List<ResourceVersion>

    suspend fun projectIdForVersion(providerId: String, versionId: String): String?
}

data class ResourceResolution(
    val entries: List<ResourceCartEntry>,
    val issues: List<ResourceIssue>,
) {
    val blocked: Boolean get() = issues.any { it.severity == ResourceIssue.Severity.BLOCKING }
}

/**
 * 购物清单自动解析器：按目标实例自动选择版本、递归补齐必需依赖、处理冲突并回溯。
 *
 * 输入条目的 `version` 字段仅作占位，会被忽略；解析成功后返回带真实版本的条目，
 * 顺序为根项目（输入顺序）后接依赖（首次发现顺序）。解析失败时 `entries` 为空且
 * `issues` 至少包含一条 BLOCKING。providerId 会规范化为小写。
 */
class ResourceResolver(
    private val catalog: ResourceCatalog,
    private val maxProjects: Int = DEFAULT_MAX_PROJECTS,
    private val maxSteps: Int = DEFAULT_MAX_STEPS,
) {
    suspend fun resolve(
        requests: List<ResourceCartEntry>,
        gameVersion: String,
        loader: String,
    ): ResourceResolution = ResolutionSession(
        catalog = catalog,
        gameVersion = gameVersion,
        loader = loader,
        maxProjects = maxProjects,
        maxSteps = maxSteps,
    ).resolve(requests)

    companion object {
        const val DEFAULT_MAX_PROJECTS = 100
        const val DEFAULT_MAX_STEPS = 5000
    }
}

private class ResolutionSession(
    private val catalog: ResourceCatalog,
    private val gameVersion: String,
    private val loader: String,
    private val maxProjects: Int,
    private val maxSteps: Int,
) {
    private val rootSpecs = LinkedHashMap<String, RootSpec>()
    private val rootKeys = ArrayList<String>()
    private val projectCache = HashMap<String, Lookup<ResourceProject?>>()
    private val versionsCache = HashMap<String, Lookup<List<ResourceVersion>>>()
    private val reverseCache = HashMap<String, Lookup<String?>>()
    private val candidateCache = HashMap<String, CandidateSource>()
    private val failures = LinkedHashMap<String, Failure>()
    private var steps = 0
    private var aborted = false

    suspend fun resolve(requests: List<ResourceCartEntry>): ResourceResolution {
        val dedupeIssues = buildRoots(requests)
        if (rootKeys.isEmpty()) return ResourceResolution(emptyList(), dedupeIssues)
        val targetIssues = buildList {
            if (gameVersion.isBlank()) {
                add(ResourceIssue(BLOCKING, "目标实例缺少 Minecraft 版本信息，无法自动选择兼容版本；请先确认实例核心版本后重试", rootIds()))
            }
            val needsLoader = rootSpecs.values.any { it.project.type in setOf("mod", "plugin", "modpack") }
            if (needsLoader && loader.isBlank()) {
                add(ResourceIssue(BLOCKING, "目标实例缺少加载器信息（如 Fabric/Forge/Paper），无法自动选择模组/插件/整合包版本", rootIds()))
            }
        }
        if (targetIssues.isNotEmpty()) return ResourceResolution(emptyList(), dedupeIssues + targetIssues)
        if (rootKeys.size > maxProjects) {
            return ResourceResolution(
                entries = emptyList(),
                issues = dedupeIssues + ResourceIssue(
                    BLOCKING,
                    "资源数量超过安全上限（$maxProjects），无法继续自动解析",
                    rootIds(),
                ),
            )
        }
        val solved = search(SolveState())
        if (solved != null) {
            return ResourceResolution(buildEntries(solved), dedupeIssues + buildSuccessIssues(solved))
        }
        val blocking = failures.values.map { ResourceIssue(BLOCKING, it.message, it.projectIds) }
        val issues = if (blocking.isEmpty()) {
            dedupeIssues + ResourceIssue(BLOCKING, "无法解析资源版本组合", rootIds())
        } else {
            dedupeIssues + blocking
        }
        return ResourceResolution(emptyList(), issues)
    }

    private fun buildRoots(requests: List<ResourceCartEntry>): List<ResourceIssue> {
        val issues = ArrayList<ResourceIssue>()
        val accepted = ArrayList<AcceptedRoot>()
        val seenKeys = HashSet<String>()
        for (request in requests) {
            val providerId = normalizeProvider(request.providerId)
            val project = request.project
            val key = resourceKey(providerId, project.id)
            if (!seenKeys.add(key)) continue
            val tokens = identityTokens(project)
            val duplicate = accepted.firstOrNull { it.providerId != providerId && it.tokens.any(tokens::contains) }
            if (duplicate != null) {
                issues += ResourceIssue(
                    INFO,
                    "已跳过重复资源：${projectName(project)}（与 ${projectName(duplicate.project)} 为同一项目，保留先出现的资源）",
                    setOf(duplicate.project.id.ifBlank { duplicate.key }, project.id.ifBlank { key }),
                )
                continue
            }
            accepted += AcceptedRoot(providerId, key, project, tokens)
            rootSpecs[key] = RootSpec(key, providerId, project)
            rootKeys += key
        }
        return issues
    }

    private fun identityTokens(project: ResourceProject): Set<String> = buildSet {
        project.slug?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { add("slug:$it") }
        normalizeName(project.name).takeIf { it.isNotEmpty() }?.let { add("name:$it") }
    }

    private fun normalizeName(name: String): String =
        name.trim().lowercase().replace(WHITESPACE_REGEX, " ")

    private suspend fun search(state: SolveState): SolveState? {
        if (aborted) return null
        val nextKey = rootKeys.firstOrNull { it !in state.assigned }
            ?: state.discovered.firstOrNull { it !in state.assigned }
            ?: return state
        val target = rootSpecs[nextKey]?.toTarget() ?: state.targets[nextKey]
        if (target == null) {
            addFailure(Failure("无法解析资源 $nextKey 的依赖信息", setOf(nextKey)))
            return null
        }
        val source = candidateSource(target)
        val candidates = candidatesFor(target, source, state)
        if (candidates.isEmpty()) return null
        for ((index, candidate) in candidates.withIndex()) {
            if (aborted) return null
            if (!consumeStep(target)) return null
            val child = state.copy()
            val failure = applyCandidate(child, target, source, candidate, fallback = index > 0)
            if (failure != null) {
                addFailure(failure)
                continue
            }
            val solved = search(child)
            if (solved != null) return solved
        }
        return null
    }

    private fun consumeStep(target: TargetSpec): Boolean {
        if (steps >= maxSteps) {
            val ids = LinkedHashSet(rootIds())
            if (target.projectId.isNotBlank()) ids += target.projectId
            if (ids.isEmpty()) ids += target.key
            addFailure(Failure("资源解析尝试次数超过安全上限（$maxSteps），已停止自动搜索", ids))
            aborted = true
            return false
        }
        steps++
        return true
    }

    private fun candidatesFor(target: TargetSpec, source: CandidateSource, state: SolveState): List<ResourceVersion> {
        val constraints = state.constraints[target.key].orEmpty().filter { it.versionId.isNotBlank() }
        val ids = constraintIds(target, state)
        if (source.projectError != null) {
            addFailure(
                Failure(
                    if (target.isRoot) {
                        "无法获取 ${source.displayName} 的项目信息（${source.projectError}）"
                    } else {
                        "缺少必需依赖 ${source.displayName}：无法获取项目信息（${source.projectError}）"
                    },
                    ids,
                ),
            )
            return emptyList()
        }
        if (source.versionsError != null) {
            addFailure(
                Failure(
                    if (target.isRoot) {
                        "获取 ${source.displayName} 的版本列表失败（${source.versionsError}）"
                    } else {
                        "缺少必需依赖 ${source.displayName}：获取版本列表失败（${source.versionsError}）"
                    },
                    ids,
                ),
            )
            return emptyList()
        }
        val fixedIds = constraints.map { it.versionId }.distinct()
        if (source.projectServerBlocked) {
            addFailure(
                Failure(
                    if (target.isRoot) {
                        "${source.displayName} 不支持服务端安装"
                    } else {
                        "缺少必需依赖 ${source.displayName}：该资源不支持服务端安装"
                    },
                    ids,
                ),
            )
            if (constraints.isNotEmpty()) addFailure(fixedConflictFailure(target, source, constraints))
            return emptyList()
        }
        if (source.candidates.isEmpty()) {
            addFailure(noCompatibleFailure(target, source, ids))
            if (constraints.isNotEmpty()) addFailure(fixedConflictFailure(target, source, constraints))
            return emptyList()
        }
        if (fixedIds.size > 1) {
            addFailure(fixedConflictFailure(target, source, constraints))
            return emptyList()
        }
        if (fixedIds.size == 1) {
            val matching = source.candidates.filter { it.id == fixedIds.single() }
            if (matching.isEmpty()) {
                addFailure(fixedConflictFailure(target, source, constraints))
                return emptyList()
            }
            return matching
        }
        return source.candidates
    }

    private fun noCompatibleFailure(target: TargetSpec, source: CandidateSource, ids: Set<String>): Failure {
        val targetText = "Minecraft ${gameVersion.ifBlank { "*" }} / ${loader.ifBlank { "*" }}"
        val message = if (target.isRoot) {
            "${source.displayName} 没有兼容 $targetText 服务端版本"
        } else {
            "缺少必需依赖 ${source.displayName}：没有兼容 $targetText 服务端版本"
        }
        return Failure(message, ids)
    }

    private fun fixedConflictFailure(
        target: TargetSpec,
        source: CandidateSource,
        constraints: List<FixedConstraint>,
    ): Failure {
        val distinctIds = constraints.map { it.versionId }.distinct()
        val ids = LinkedHashSet<String>()
        ids += target.projectId.ifBlank { target.key }
        constraints.forEach { ids += it.parentProjectId.ifBlank { it.parentKey } }
        val message = if (distinctIds.size > 1) {
            val requirements = constraints.distinctBy { it.parentKey to it.versionId }
                .joinToString("；") { "${it.parentName} 需要 ${source.displayName} 的版本 ${it.versionId}" }
            "版本约束冲突：${source.displayName} 被要求使用多个固定版本（$requirements）"
        } else {
            val versionId = distinctIds.firstOrNull().orEmpty()
            val parents = constraints.distinctBy { it.parentKey }.joinToString("、") { it.parentName }
            "版本约束冲突：${parents} 需要 ${source.displayName} 的版本 ${versionId}，但该版本不存在或不兼容 " +
                "Minecraft ${gameVersion.ifBlank { "*" }} / ${loader.ifBlank { "*" }}（服务端）"
        }
        return Failure(message, ids)
    }

    private fun constraintIds(target: TargetSpec, state: SolveState): Set<String> = buildSet {
        add(target.projectId.ifBlank { target.key })
        state.requiredBy[target.key].orEmpty().forEach { add(it) }
        state.constraints[target.key].orEmpty().forEach { add(it.parentProjectId.ifBlank { it.parentKey }) }
    }

    private suspend fun candidateSource(target: TargetSpec): CandidateSource {
        candidateCache[target.key]?.let { return it }
        val source = loadCandidateSource(target)
        candidateCache[target.key] = source
        return source
    }

    private suspend fun loadCandidateSource(target: TargetSpec): CandidateSource {
        var fetched: ResourceProject? = null
        var projectError: String? = null
        if (!target.isRoot) {
            when (val lookup = fetchProject(target.providerId, target.projectId, target.fallbackType)) {
                is Lookup.Failed -> projectError = lookup.description
                is Lookup.Present -> fetched = lookup.value
            }
        }
        val knownProject = if (target.isRoot) target.rootProject else fetched
        val type = if (target.isRoot) {
            target.rootProject?.type.orEmpty()
        } else {
            fetched?.type?.takeIf { it.isNotBlank() } ?: target.fallbackType.ifBlank { "mod" }
        }
        val displayName = knownProject?.name?.takeIf { it.isNotBlank() }
            ?: target.projectId.ifBlank { target.key }.ifBlank { "未知资源" }
        val carrier = knownProject ?: ResourceProject(
            id = target.projectId,
            name = displayName,
            summary = "",
            author = "",
            iconUrl = null,
            downloads = 0,
            updatedAt = "",
            type = type,
            loaders = emptyList(),
            gameVersions = emptyList(),
            serverCompatible = true,
            providerId = target.providerId,
        )
        // 根清单可能只有数据包而不需要 loader；若其必需依赖是模组/插件等，没有 loader 时不能把空值当通配。
        if (loader.isBlank() && type != "datapack") {
            return CandidateSource(
                project = carrier,
                displayName = displayName,
                type = type,
                projectServerBlocked = false,
                candidates = emptyList(),
                projectError = "目标实例缺少加载器信息，无法判断该资源所需的兼容版本",
            )
        }
        if (projectError != null) {
            return CandidateSource(
                project = carrier,
                displayName = displayName,
                type = type,
                projectServerBlocked = false,
                candidates = emptyList(),
                projectError = projectError,
            )
        }
        val versionsLookup = fetchVersions(target, carrier, type)
        if (versionsLookup is Lookup.Failed) {
            return CandidateSource(
                project = carrier,
                displayName = displayName,
                type = type,
                projectServerBlocked = false,
                candidates = emptyList(),
                versionsError = versionsLookup.description,
            )
        }
        // CurseForge 的项目级 serverCompatible 只是 latestFiles 的近似值；不能据此短路，
        // 必须继续查询版本并按每个文件的 Client/Server 标签判断（旧版可能仍兼容服务端）。
        val projectServerBlocked = knownProject?.serverCompatible == false &&
            !target.providerId.equals("curseforge", ignoreCase = true)
        val compatible = if (projectServerBlocked) {
            emptyList()
        } else {
            (versionsLookup as Lookup.Present).value
                .filter { version ->
                    version.isCompatibleWith(gameVersion, loader, type) &&
                        version.hasCompleteCompatibilityMetadata(gameVersion, loader, type)
                }
                .sortedWith(VERSION_PREFERENCE)
                .distinctBy { it.id }
        }
        return CandidateSource(
            project = carrier,
            displayName = displayName,
            type = type,
            projectServerBlocked = projectServerBlocked,
            candidates = compatible,
        )
    }

    private suspend fun applyCandidate(
        state: SolveState,
        target: TargetSpec,
        source: CandidateSource,
        candidate: ResourceVersion,
        fallback: Boolean,
    ): Failure? {
        val key = target.key
        val providerId = target.providerId
        val project = source.project
        val projectId = target.projectId.ifBlank { project.id.ifBlank { key } }
        val name = source.displayName
        val type = source.type

        val constraints = state.constraints[key].orEmpty()
        val fixedRequired = constraints.map { it.versionId }.distinct()
        if (fixedRequired.any { it != candidate.id }) {
            val parent = constraints.firstOrNull()
            return Failure(
                "版本约束冲突：${parent?.parentName ?: name} 需要 ${name} 的版本 ${fixedRequired.first()}，" +
                    "但已选择版本 ${versionLabel(candidate)}",
                setOfNotNull(projectId, parent?.parentProjectId),
            )
        }

        val incompatibilities = ArrayList<Incompatibility>()
        for (dependency in candidate.dependencies) {
            if (dependency.type.trim().lowercase() != "incompatible") continue
            when (val lookup = lookupDependencyProject(providerId, dependency)) {
                is DependencyLookup.Error -> return Failure(
                    "无法检查 ${name} 的不兼容依赖：反查版本 ${dependency.versionId.orEmpty()} 所属项目失败（${lookup.description}）",
                    setOf(projectId),
                )
                is DependencyLookup.Unknown -> {
                    val versionId = dependency.versionId?.takeIf { it.isNotBlank() } ?: continue
                    incompatibilities += Incompatibility(
                        targetKey = null,
                        targetVersionId = versionId,
                        ownerProviderId = providerId,
                    )
                }
                is DependencyLookup.Found -> {
                    val targetKey = resourceKey(providerId, lookup.projectId)
                    if (targetKey == key) continue
                    // 单来源清单不需要为未选中的不兼容目标做额外项目查询；仅跨来源时解析 slug/名称等价。
                    val hasOtherProvider = state.assigned.values.any { it.providerId != providerId } ||
                        rootSpecs.values.any { it.providerId != providerId }
                    val targetTokens = if (!hasOtherProvider) emptySet() else when (val depProject = fetchProject(providerId, lookup.projectId)) {
                        is Lookup.Present -> depProject.value?.let(::identityTokens).orEmpty()
                        // 身份查询失败不能 fail-open：否则可能漏掉跨来源等价项目的冲突。
                        is Lookup.Failed -> return Failure(
                            "无法检查 ${name} 的不兼容依赖：读取等价项目 ${lookup.projectId} 的身份失败（${depProject.description}）",
                            setOf(projectId, lookup.projectId),
                        )
                    }
                    incompatibilities += Incompatibility(
                        targetKey = targetKey,
                        targetVersionId = dependency.versionId?.takeIf { it.isNotBlank() },
                        ownerProviderId = providerId,
                        targetTokens = targetTokens,
                    )
                }
            }
        }
        for (incompatibility in incompatibilities) {
            val conflict = state.assigned.values.firstOrNull {
                it.key != key && incompatibility.matches(it.key, it.providerId, it.version.id, identityTokens(it.project))
            }
            if (conflict != null) {
                return Failure("${name} 与 ${conflict.projectName} 不兼容", setOf(projectId, conflict.projectId))
            }
        }
        for (existing in state.assigned.values) {
            if (existing.key == key) continue
            if (existing.incompatibilities.any { it.matches(key, providerId, candidate.id, identityTokens(project)) }) {
                return Failure("${existing.projectName} 与 ${name} 不兼容", setOf(existing.projectId, projectId))
            }
        }

        val primary = primaryFile(candidate)
        val fileKey = primary?.let { collisionKey(type, it) }
        val owner = fileKey?.let { state.fileOwners[it] }
        if (primary != null && fileKey != null && owner != null) {
            return Failure(
                "多个资源将写入同一文件：${fileDisplayPath(type, primary)}（${owner.name} 与 ${name}）",
                setOf(owner.projectId, projectId),
            )
        }

        state.assigned[key] = Assignment(
            key = key,
            providerId = providerId,
            projectId = projectId,
            project = project,
            projectName = name,
            version = candidate,
            fallback = fallback,
            incompatibilities = incompatibilities,
        )
        if (fileKey != null) state.fileOwners[fileKey] = FileOwner(projectId, name)

        for (dependency in candidate.dependencies) {
            if (dependency.type.trim().lowercase() != "required") continue
            val failure = applyRequiredDependency(state, target, type, candidate, dependency, name, projectId)
            if (failure != null) return failure
        }
        return null
    }

    private suspend fun applyRequiredDependency(
        state: SolveState,
        parent: TargetSpec,
        parentType: String,
        candidate: ResourceVersion,
        dependency: ResourceDependency,
        parentName: String,
        parentProjectId: String,
    ): Failure? {
        val providerId = parent.providerId
        val fixedVersionId = dependency.versionId?.takeIf { it.isNotBlank() }
        val targetProjectId = when (val resolved = lookupDependencyProject(providerId, dependency)) {
            is DependencyLookup.Found -> resolved.projectId
            is DependencyLookup.Unknown -> return Failure(
                "缺少必需依赖：${parentName} 有无法识别的必需依赖（${resolved.reason}）",
                setOf(parentProjectId),
            )
            is DependencyLookup.Error -> return Failure(
                "缺少必需依赖：${parentName} 的必需依赖版本 ${dependency.versionId.orEmpty()} 无法反查所属项目（${resolved.description}）",
                setOf(parentProjectId),
            )
        }
        val targetKey = resourceKey(providerId, targetProjectId)
        if (targetKey == parent.key) {
            if (fixedVersionId != null && fixedVersionId != candidate.id) {
                return Failure(
                    "版本约束冲突：${parentName} 需要 ${parentName} 的版本 ${fixedVersionId}，但已选择版本 ${versionLabel(candidate)}",
                    setOf(parentProjectId),
                )
            }
            return null
        }
        // 跨 provider 等价资源：清单里已选中同 slug/名称的根或依赖时复用，不再重复安装另一来源的同一模组。
        val hasOtherProvider = rootSpecs.values.any { it.providerId != providerId } || state.assigned.values.any { it.providerId != providerId }
        val dependencyProject = if (!hasOtherProvider) null else when (val lookup = fetchProject(providerId, targetProjectId, parentType)) {
            is Lookup.Present -> lookup.value
            // 跨来源等价身份无法确认时必须阻断，不能继续把另一来源的同一资源重复加入计划。
            is Lookup.Failed -> return Failure(
                "无法确认 ${parentName} 的必需依赖 ${targetProjectId} 是否已由另一来源等价资源满足（${lookup.description}）",
                setOf(parentProjectId, targetProjectId),
            )
        }
        val dependencyTokens = dependencyProject?.let(::identityTokens).orEmpty()
        val duplicate = if (dependencyTokens.isNotEmpty()) {
            state.assigned.values.firstOrNull {
                it.key != parent.key && identityTokens(it.project).any(dependencyTokens::contains)
            }
        } else null
        if (duplicate != null) {
            if (fixedVersionId != null &&
                (duplicate.providerId != providerId || duplicate.version.id != fixedVersionId)
            ) {
                return Failure(
                    "版本约束冲突：${parentName} 需要 ${duplicate.projectName} 的版本 $fixedVersionId，" +
                        "但清单中已选择${if (duplicate.providerId != providerId) "另一来源的" else ""} ${duplicate.projectName}（${versionLabel(duplicate.version)}）",
                    setOf(parentProjectId, duplicate.projectId),
                )
            }
            state.requiredBy.getOrPut(duplicate.key) { LinkedHashSet() } += parentProjectId.ifBlank { parent.key }
            return null
        }
        val equivalentRoot = if (dependencyTokens.isNotEmpty()) {
            rootSpecs.values.firstOrNull {
                it.key != parent.key && identityTokens(it.project).any(dependencyTokens::contains)
            }
        } else null
        if (equivalentRoot != null) {
            val rootKey = equivalentRoot.key
            state.requiredBy.getOrPut(rootKey) { LinkedHashSet() } += parentProjectId.ifBlank { parent.key }
            if (fixedVersionId != null) {
                val list = state.constraints.getOrPut(rootKey) { ArrayList() }
                if (list.none { it.parentKey == parent.key && it.versionId == fixedVersionId && it.parentProjectId == parentProjectId }) {
                    list += FixedConstraint(fixedVersionId, parent.key, parentProjectId, parentName)
                }
            }
            return null
        }
        // 两个来源的根都要在依赖分配前选定：它们的等价必需依赖会先后进入 discovered。
        // 必须在此处合并尚未分配的等价 pending 目标，否则稍后会被当成两个项目（重复安装或误报文件名冲突）。
        if (dependencyTokens.isNotEmpty()) {
            for (pending in state.targets.values.toList()) {
                if (pending.isRoot || pending.key == parent.key || pending.key in state.assigned ||
                    pending.key !in state.discovered) continue
                val pendingIdentity = fetchProject(pending.providerId, pending.projectId, pending.fallbackType)
                if (pendingIdentity is Lookup.Failed) {
                    return Failure(
                        "无法确认 ${parentName} 的必需依赖 ${targetProjectId} 是否已由另一来源等价资源满足（${pendingIdentity.description}）",
                        setOf(parentProjectId, targetProjectId),
                    )
                }
                val pendingTokens = (pendingIdentity as Lookup.Present).value?.let(::identityTokens).orEmpty()
                if (pendingTokens.none(dependencyTokens::contains)) continue
                if (fixedVersionId != null && pending.providerId != providerId) {
                    return Failure(
                        "版本约束冲突：${parentName} 需要 ${dependencyProject?.name ?: targetProjectId} 的版本 $fixedVersionId，" +
                            "但已排队的是另一来源的等价资源",
                        setOf(parentProjectId, targetProjectId),
                    )
                }
                state.requiredBy.getOrPut(pending.key) { LinkedHashSet() } += parentProjectId.ifBlank { parent.key }
                if (fixedVersionId != null) {
                    val list = state.constraints.getOrPut(pending.key) { ArrayList() }
                    if (list.none { it.parentKey == parent.key && it.versionId == fixedVersionId && it.parentProjectId == parentProjectId }) {
                        list += FixedConstraint(fixedVersionId, parent.key, parentProjectId, parentName)
                    }
                }
                return null
            }
        }
        state.requiredBy.getOrPut(targetKey) { LinkedHashSet() } += parentProjectId.ifBlank { parent.key }
        val existing = state.assigned[targetKey]
        if (existing != null) {
            if (fixedVersionId != null && existing.version.id != fixedVersionId) {
                return Failure(
                    "版本约束冲突：${parentName} 需要 ${existing.projectName} 的版本 ${fixedVersionId}，" +
                        "但已选择版本 ${versionLabel(existing.version)}",
                    setOf(parentProjectId, existing.projectId),
                )
            }
            return null
        }
        if (rootSpecs[targetKey] == null && targetKey !in state.discovered) {
            if (rootKeys.size + state.discovered.size + 1 > maxProjects) {
                return Failure(
                    "依赖数量超过安全上限（$maxProjects），无法继续自动解析",
                    setOf(parentProjectId, targetProjectId),
                )
            }
            state.discovered += targetKey
            state.targets[targetKey] = TargetSpec(
                key = targetKey,
                providerId = providerId,
                projectId = targetProjectId,
                isRoot = false,
                rootProject = null,
                fallbackType = parentType.ifBlank { "mod" },
            )
        }
        if (fixedVersionId != null) {
            val list = state.constraints.getOrPut(targetKey) { ArrayList() }
            if (list.none { it.parentKey == parent.key && it.versionId == fixedVersionId && it.parentProjectId == parentProjectId }) {
                list += FixedConstraint(fixedVersionId, parent.key, parentProjectId, parentName)
            }
        }
        return null
    }

    private suspend fun lookupDependencyProject(
        providerId: String,
        dependency: ResourceDependency,
    ): DependencyLookup {
        val projectId = dependency.projectId?.takeIf { it.isNotBlank() }
        if (projectId != null) return DependencyLookup.Found(projectId)
        val versionId = dependency.versionId?.takeIf { it.isNotBlank() }
            ?: return DependencyLookup.Unknown("未提供项目 ID 或版本 ID")
        return when (val lookup = fetchProjectIdForVersion(providerId, versionId)) {
            is Lookup.Failed -> DependencyLookup.Error(lookup.description)
            is Lookup.Present -> lookup.value?.takeIf { it.isNotBlank() }?.let { DependencyLookup.Found(it) }
                ?: DependencyLookup.Unknown("无法根据版本 $versionId 反查所属项目")
        }
    }

    private suspend fun fetchProject(
        providerId: String,
        projectId: String,
        typeHint: String? = null,
    ): Lookup<ResourceProject?> {
        val baseKey = resourceKey(providerId, projectId)
        val key = if (typeHint.isNullOrBlank()) baseKey else "$baseKey#${typeHint.lowercase()}"
        projectCache[key]?.let { return it }
        val lookup: Lookup<ResourceProject?> = try {
            Lookup.Present(if (typeHint.isNullOrBlank()) catalog.project(providerId, projectId) else catalog.project(providerId, projectId, typeHint))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Lookup.Failed(describeError(error))
        }
        projectCache[key] = lookup
        return lookup
    }

    private suspend fun fetchVersions(
        target: TargetSpec,
        project: ResourceProject,
        type: String,
    ): Lookup<List<ResourceVersion>> {
        versionsCache[target.key]?.let { return it }
        val filter = ResourceFilter(
            type = type,
            gameVersion = gameVersion,
            loader = loader,
            serverOnly = true,
            providerId = target.providerId,
        )
        val lookup: Lookup<List<ResourceVersion>> = try {
            Lookup.Present(catalog.versions(target.providerId, project, filter))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Lookup.Failed(describeError(error))
        }
        versionsCache[target.key] = lookup
        return lookup
    }

    private suspend fun fetchProjectIdForVersion(providerId: String, versionId: String): Lookup<String?> {
        val key = "${normalizeProvider(providerId)}:${versionId.trim().lowercase()}"
        reverseCache[key]?.let { return it }
        val lookup: Lookup<String?> = try {
            Lookup.Present(catalog.projectIdForVersion(providerId, versionId))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Lookup.Failed(describeError(error))
        }
        reverseCache[key] = lookup
        return lookup
    }

    private fun addFailure(failure: Failure) {
        val ids = LinkedHashSet<String>()
        failure.projectIds.forEach { if (it.isNotBlank()) ids += it }
        val safeIds: Set<String> = if (ids.isEmpty()) {
            val roots = LinkedHashSet(rootIds())
            if (roots.isEmpty()) roots.add("资源清单")
            roots
        } else {
            ids
        }
        val key = failure.message + '\u0000' + safeIds.sorted().joinToString(",")
        if (key !in failures) failures[key] = failure.copy(projectIds = safeIds)
    }

    private fun buildEntries(state: SolveState): List<ResourceCartEntry> {
        val entries = ArrayList<ResourceCartEntry>()
        rootKeys.forEach { key ->
            state.assigned[key]?.let { entries += ResourceCartEntry(it.project, it.version, it.providerId) }
        }
        state.discovered.forEach { key ->
            state.assigned[key]?.let { entries += ResourceCartEntry(it.project, it.version, it.providerId) }
        }
        return entries
    }

    private fun buildSuccessIssues(state: SolveState): List<ResourceIssue> {
        val issues = ArrayList<ResourceIssue>()
        for (key in rootKeys) {
            val assignment = state.assigned[key] ?: continue
            appendSelectionIssues(issues, assignment, autoAdded = false)
        }
        for (key in state.discovered) {
            val assignment = state.assigned[key] ?: continue
            appendSelectionIssues(issues, assignment, autoAdded = true)
        }
        return issues
    }

    private fun appendSelectionIssues(
        issues: MutableList<ResourceIssue>,
        assignment: Assignment,
        autoAdded: Boolean,
    ) {
        val name = assignment.projectName
        val number = versionLabel(assignment.version)
        val targetText = "${loader.ifBlank { "*" }}/${gameVersion.ifBlank { "*" }}"
        val ids = setOf(assignment.projectId)
        if (autoAdded) {
            issues += ResourceIssue(INFO, "已自动加入必需依赖：$name", ids)
        }
        issues += ResourceIssue(INFO, "$name 自动选择版本 $number（$targetText）", ids)
        if (assignment.fallback) {
            issues += ResourceIssue(INFO, "$name 的最新兼容版本不可用，已回退选择版本 $number（$targetText）", ids)
        }
        val release = assignment.version.releaseType?.trim()?.lowercase().orEmpty()
        if (release == "beta" || release == "alpha") {
            issues += ResourceIssue(WARNING, "$name 没有可用的稳定版，自动选择 $release 版本 $number", ids)
        } else if (release != "release") {
            issues += ResourceIssue(WARNING, "$name 的版本发布类型未知，自动选择版本 $number", ids)
        }
    }

    private fun rootIds(): Set<String> = rootSpecs.values.mapTo(LinkedHashSet()) {
        it.project.id.ifBlank { it.key }
    }

    private fun primaryFile(version: ResourceVersion): ResourceFile? =
        version.files.firstOrNull { it.primary } ?: version.files.firstOrNull()

    private fun collisionKey(type: String, file: ResourceFile): String? {
        if (file.filename.isBlank()) return null
        return "${type.trim().lowercase()}|${file.filename.lowercase()}"
    }

    private fun fileDisplayPath(type: String, file: ResourceFile): String =
        "${resourceDirectory(type)}/${file.filename.lowercase()}"

    private fun resourceDirectory(type: String): String {
        val normalized = type.trim().lowercase()
        return when (normalized) {
            "mod" -> "mods"
            "plugin" -> "plugins"
            "datapack" -> "datapacks"
            "modpack" -> "modpacks"
            "resourcepack", "resource_pack" -> "resourcepacks"
            "shader", "shaderpack" -> "shaderpacks"
            else -> when {
                normalized.isEmpty() -> "resources"
                normalized.endsWith("s") -> normalized
                else -> "${normalized}s"
            }
        }
    }

    private fun versionLabel(version: ResourceVersion): String =
        version.number.ifBlank { version.name.ifBlank { version.id } }

    private fun projectName(project: ResourceProject): String =
        project.name.ifBlank { project.id.ifBlank { "未知资源" } }

    private fun normalizeProvider(providerId: String): String = providerId.trim().lowercase()

    private fun resourceKey(providerId: String, projectId: String): String =
        "${normalizeProvider(providerId)}:${projectId.trim().lowercase()}"

    private fun describeError(error: Throwable): String {
        val raw = error.message?.trim().orEmpty()
            .ifEmpty { "未知错误" }
        return raw.replace(WHITESPACE_REGEX, " ").take(200)
    }

    private data class RootSpec(
        val key: String,
        val providerId: String,
        val project: ResourceProject,
    ) {
        fun toTarget(): TargetSpec = TargetSpec(
            key = key,
            providerId = providerId,
            projectId = project.id.ifBlank { key },
            isRoot = true,
            rootProject = project,
            fallbackType = project.type,
        )
    }

    private data class AcceptedRoot(
        val providerId: String,
        val key: String,
        val project: ResourceProject,
        val tokens: Set<String>,
    )

    private data class TargetSpec(
        val key: String,
        val providerId: String,
        val projectId: String,
        val isRoot: Boolean,
        val rootProject: ResourceProject?,
        val fallbackType: String,
    )

    private data class CandidateSource(
        val project: ResourceProject,
        val displayName: String,
        val type: String,
        val projectServerBlocked: Boolean,
        val candidates: List<ResourceVersion>,
        val projectError: String? = null,
        val versionsError: String? = null,
    )

    private data class Assignment(
        val key: String,
        val providerId: String,
        val projectId: String,
        val project: ResourceProject,
        val projectName: String,
        val version: ResourceVersion,
        val fallback: Boolean,
        val incompatibilities: List<Incompatibility>,
    )

    private data class FixedConstraint(
        val versionId: String,
        val parentKey: String,
        val parentProjectId: String,
        val parentName: String,
    )

    private data class Incompatibility(
        val targetKey: String?,
        val targetVersionId: String?,
        val ownerProviderId: String,
        val targetTokens: Set<String> = emptySet(),
    ) {
        fun matches(projectKey: String, providerId: String, versionId: String, tokens: Set<String>): Boolean {
            if (targetKey != null) {
                val sameProject = targetKey == projectKey ||
                    (ownerProviderId != providerId && targetTokens.isNotEmpty() && targetTokens.any(tokens::contains))
                if (!sameProject) return false
                if (targetVersionId == null) return true
                // 固定 versionId 只在同一 provider 下可精确比较；跨来源等价项目无法比较版本号，按项目级不兼容从严处理。
                return if (ownerProviderId == providerId) targetVersionId == versionId else true
            }
            return targetVersionId != null && ownerProviderId == providerId && targetVersionId == versionId
        }
    }

    private data class FileOwner(
        val projectId: String,
        val name: String,
    )

    private data class Failure(
        val message: String,
        val projectIds: Set<String>,
    )

    private class SolveState(
        val assigned: LinkedHashMap<String, Assignment> = LinkedHashMap(),
        val constraints: LinkedHashMap<String, MutableList<FixedConstraint>> = LinkedHashMap(),
        val requiredBy: LinkedHashMap<String, LinkedHashSet<String>> = LinkedHashMap(),
        val discovered: LinkedHashSet<String> = LinkedHashSet(),
        val targets: LinkedHashMap<String, TargetSpec> = LinkedHashMap(),
        val fileOwners: LinkedHashMap<String, FileOwner> = LinkedHashMap(),
    ) {
        fun copy(): SolveState = SolveState(
            assigned = LinkedHashMap(assigned),
            constraints = LinkedHashMap(constraints.mapValues { it.value.toMutableList() }),
            requiredBy = LinkedHashMap(requiredBy.mapValues { LinkedHashSet(it.value) }),
            discovered = LinkedHashSet(discovered),
            targets = LinkedHashMap(targets),
            fileOwners = LinkedHashMap(fileOwners),
        )
    }

    private sealed interface Lookup<out T> {
        data class Present<T>(val value: T) : Lookup<T>
        data class Failed(val description: String) : Lookup<Nothing>
    }

    private sealed interface DependencyLookup {
        data class Found(val projectId: String) : DependencyLookup
        data class Unknown(val reason: String) : DependencyLookup
        data class Error(val description: String) : DependencyLookup
    }
}

private val WHITESPACE_REGEX = Regex("\\s+")

private fun releaseRank(releaseType: String?): Int = when (releaseType?.trim()?.lowercase()) {
    "release" -> 0
    "beta" -> 1
    "alpha" -> 2
    else -> 3
}

private fun publishKey(publishedAt: String?): String {
    val raw = publishedAt?.trim().orEmpty()
    if (raw.isEmpty()) return ""
    val digits = raw.take(19).filter(Char::isDigit).take(14)
    return if (digits.isEmpty()) "" else digits.padEnd(14, '0')
}

private val VERSION_PREFERENCE: Comparator<ResourceVersion> = Comparator { left, right ->
    var result = releaseRank(left.releaseType) - releaseRank(right.releaseType)
    if (result != 0) return@Comparator result
    result = publishKey(right.publishedAt).compareTo(publishKey(left.publishedAt))
    if (result != 0) return@Comparator result
    result = versionNumberOrder(right.number, left.number)
    if (result != 0) return@Comparator result
    left.id.lowercase().compareTo(right.id.lowercase())
}

private fun versionNumberOrder(left: String, right: String): Int {
    val a = left.lowercase()
    val b = right.lowercase()
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i].isDigit() && b[j].isDigit()) {
            var iEnd = i
            while (iEnd < a.length && a[iEnd].isDigit()) iEnd++
            var jEnd = j
            while (jEnd < b.length && b[jEnd].isDigit()) jEnd++
            val aNumber = a.substring(i, iEnd).trimStart('0').ifEmpty { "0" }
            val bNumber = b.substring(j, jEnd).trimStart('0').ifEmpty { "0" }
            if (aNumber.length != bNumber.length) return aNumber.length.compareTo(bNumber.length)
            val compared = aNumber.compareTo(bNumber)
            if (compared != 0) return compared
            i = iEnd
            j = jEnd
        } else {
            if (a[i] != b[j]) return a[i].compareTo(b[j])
            i++
            j++
        }
    }
    return (a.length - i).compareTo(b.length - j)
}
