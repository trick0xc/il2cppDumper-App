package com.dhg0x.il2cpp.unity

/** Unity class ids (ClassIDReference), the names Unity itself uses. */
object ClassIds {
    const val GAME_OBJECT = 1
    const val TEXTURE_2D = 28
    const val MESH = 43
    const val TEXT_ASSET = 49
    const val AUDIO_CLIP = 83
    const val MONO_BEHAVIOUR = 114
    const val MONO_SCRIPT = 115
    const val ASSET_BUNDLE = 142
    const val SPRITE = 213

    private val names: Map<Int, String> = hashMapOf(
        0 to "Object", 1 to "GameObject", 2 to "Component", 3 to "LevelGameManager",
        4 to "Transform", 5 to "TimeManager", 6 to "GlobalGameManager", 8 to "Behaviour",
        9 to "GameManager", 11 to "AudioManager", 12 to "ParticleAnimator", 13 to "InputManager",
        15 to "EllipsoidParticleEmitter", 17 to "Pipeline", 18 to "EditorExtension", 19 to "Physics2DSettings",
        20 to "Camera", 21 to "Material", 23 to "MeshRenderer", 25 to "Renderer",
        26 to "ParticleRenderer", 27 to "Texture", 28 to "Texture2D", 29 to "OcclusionCullingSettings",
        30 to "GraphicsSettings", 33 to "MeshFilter", 41 to "OcclusionPortal", 43 to "Mesh",
        45 to "Skybox", 47 to "QualitySettings", 48 to "Shader", 49 to "TextAsset",
        50 to "Rigidbody2D", 51 to "Physics2DManager", 53 to "Collider2D", 54 to "Rigidbody",
        55 to "PhysicsManager", 56 to "Collider", 57 to "Joint", 58 to "CircleCollider2D",
        59 to "HingeJoint", 60 to "PolygonCollider2D", 61 to "BoxCollider2D", 62 to "PhysicsMaterial2D",
        64 to "MeshCollider", 65 to "BoxCollider", 66 to "CompositeCollider2D", 68 to "EdgeCollider2D",
        70 to "CapsuleCollider2D", 72 to "ComputeShader", 74 to "AnimationClip", 75 to "ConstantForce",
        76 to "WorldParticleCollider", 78 to "TagManager", 81 to "AudioListener", 82 to "AudioSource",
        83 to "AudioClip", 84 to "RenderTexture", 86 to "CustomRenderTexture", 87 to "MeshParticleEmitter",
        88 to "ParticleEmitter", 89 to "Cubemap", 90 to "Avatar", 91 to "AnimatorController",
        92 to "GUILayer", 93 to "RuntimeAnimatorController", 94 to "ScriptMapper", 95 to "Animator",
        96 to "TrailRenderer", 98 to "DelayedCallManager", 102 to "TextMesh", 104 to "RenderSettings",
        108 to "Light", 109 to "CGProgram", 110 to "BaseAnimationTrack", 111 to "Animation",
        114 to "MonoBehaviour", 115 to "MonoScript", 116 to "MonoManager", 117 to "Texture3D",
        118 to "NewAnimationTrack", 119 to "Projector", 120 to "LineRenderer", 121 to "Flare",
        122 to "Halo", 123 to "LensFlare", 124 to "FlareLayer", 125 to "HaloLayer",
        126 to "NavMeshProjectSettings", 127 to "HaloManager", 128 to "Font", 129 to "PlayerSettings",
        130 to "NamedObject", 131 to "GUITexture", 132 to "GUIText", 133 to "GUIElement",
        134 to "PhysicMaterial", 135 to "SphereCollider", 136 to "CapsuleCollider", 137 to "SkinnedMeshRenderer",
        138 to "FixedJoint", 140 to "RaycastCollider", 141 to "BuildSettings", 142 to "AssetBundle",
        143 to "CharacterController", 144 to "CharacterJoint", 145 to "SpringJoint", 146 to "WheelCollider",
        147 to "ResourceManager", 148 to "NetworkView", 149 to "NetworkManager", 150 to "PreloadData",
        152 to "MovieTexture", 153 to "ConfigurableJoint", 154 to "TerrainCollider", 155 to "MasterServerInterface",
        156 to "TerrainData", 157 to "LightmapSettings", 158 to "WebCamTexture", 159 to "EditorSettings",
        160 to "InteractiveCloth", 161 to "ClothRenderer", 162 to "EditorUserSettings", 163 to "SkinnedCloth",
        164 to "AudioReverbFilter", 165 to "AudioHighPassFilter", 166 to "AudioChorusFilter", 167 to "AudioReverbZone",
        168 to "AudioEchoFilter", 169 to "AudioLowPassFilter", 170 to "AudioDistortionFilter", 171 to "SparseTexture",
        180 to "AudioBehaviour", 181 to "AudioFilter", 182 to "WindZone", 183 to "Cloth",
        184 to "SubstanceArchive", 185 to "ProceduralMaterial", 186 to "ProceduralTexture", 187 to "Texture2DArray",
        188 to "CubemapArray", 191 to "OffMeshLink", 192 to "OcclusionArea", 193 to "Tree",
        194 to "NavMeshObsolete", 195 to "NavMeshAgent", 196 to "NavMeshSettings", 197 to "LightProbesLegacy",
        198 to "ParticleSystem", 199 to "ParticleSystemRenderer", 200 to "ShaderVariantCollection", 205 to "LODGroup",
        206 to "BlendTree", 207 to "Motion", 208 to "NavMeshObstacle", 210 to "SortingGroup",
        212 to "SpriteRenderer", 213 to "Sprite", 214 to "CachedSpriteAtlas", 215 to "ReflectionProbe",
        216 to "ReflectionProbes", 218 to "Terrain", 220 to "LightProbeGroup", 221 to "AnimatorOverrideController",
        222 to "CanvasRenderer", 223 to "Canvas", 224 to "RectTransform", 225 to "CanvasGroup",
        226 to "BillboardAsset", 227 to "BillboardRenderer", 228 to "SpeedTreeWindAsset", 229 to "AnchoredJoint2D",
        230 to "Joint2D", 231 to "SpringJoint2D", 232 to "DistanceJoint2D", 233 to "HingeJoint2D",
        234 to "SliderJoint2D", 235 to "WheelJoint2D", 236 to "ClusterInputManager", 237 to "BaseVideoTexture",
        238 to "NavMeshData", 240 to "AudioMixer", 241 to "AudioMixerController", 243 to "AudioMixerGroupController",
        244 to "AudioMixerEffectController", 245 to "AudioMixerSnapshotController", 246 to "PhysicsUpdateBehaviour2D", 247 to "ConstantForce2D",
        248 to "Effector2D", 249 to "AreaEffector2D", 250 to "PointEffector2D", 251 to "PlatformEffector2D",
        252 to "SurfaceEffector2D", 253 to "BuoyancyEffector2D", 254 to "RelativeJoint2D", 255 to "FixedJoint2D",
        256 to "FrictionJoint2D", 257 to "TargetJoint2D", 258 to "LightProbes", 259 to "LightProbeProxyVolume",
        271 to "SampleClip", 272 to "AudioMixerSnapshot", 273 to "AudioMixerGroup", 280 to "NScreenBridge",
        290 to "AssetBundleManifest", 292 to "UnityAdsManager", 300 to "RuntimeInitializeOnLoadManager", 301 to "CloudWebServicesManager",
        303 to "UnityAnalyticsManager", 304 to "CrashReportManager", 305 to "PerformanceReportingManager", 310 to "UnityConnectSettings",
        319 to "AvatarMask", 320 to "PlayableDirector", 328 to "VideoPlayer", 329 to "VideoClip",
        330 to "ParticleSystemForceField", 331 to "SpriteMask", 362 to "WorldAnchor", 363 to "OcclusionCullingData",
        1000 to "SmallestEditorClassID", 1001 to "PrefabInstance", 1002 to "EditorExtensionImpl", 1003 to "AssetImporter",
        1004 to "AssetDatabaseV1", 1005 to "Mesh3DSImporter", 1006 to "TextureImporter", 1007 to "ShaderImporter",
        1008 to "ComputeShaderImporter", 1020 to "AudioImporter", 1026 to "HierarchyState", 1027 to "GUIDSerializer",
        1028 to "AssetMetaData", 1029 to "DefaultAsset", 1030 to "DefaultImporter", 1031 to "TextScriptImporter",
        1032 to "SceneAsset", 1034 to "NativeFormatImporter", 1035 to "MonoImporter", 1037 to "AssetServerCache",
        1038 to "LibraryAssetImporter", 1040 to "ModelImporter", 1041 to "FBXImporter", 1042 to "TrueTypeFontImporter",
        1044 to "MovieImporter", 1045 to "EditorBuildSettings", 1046 to "DDSImporter", 1048 to "InspectorExpandedState",
        1049 to "AnnotationManager", 1050 to "PluginImporter", 1051 to "EditorUserBuildSettings", 1052 to "PVRImporter",
        1053 to "ASTCImporter", 1054 to "KTXImporter", 1055 to "IHVImageFormatImporter", 1101 to "AnimatorStateTransition",
        1102 to "AnimatorState", 1105 to "HumanTemplate", 1107 to "AnimatorStateMachine", 1108 to "PreviewAnimationClip",
        1109 to "AnimatorTransition", 1110 to "SpeedTreeImporter", 1111 to "AnimatorTransitionBase", 1112 to "SubstanceImporter",
        1113 to "LightmapParameters", 1120 to "LightingDataAsset", 1121 to "GISRaster", 1122 to "GISRasterImporter",
        1123 to "CadImporter", 1124 to "SketchUpImporter", 1125 to "BuildReport", 1126 to "PackedAssets",
        1127 to "VideoClipImporter", 2000 to "ActivationLogComponent", 100000 to "int", 100001 to "bool",
        100002 to "float", 100003 to "MonoObject", 100004 to "Collision", 100005 to "Vector3f",
        100006 to "RootMotionData", 100007 to "Collision2D", 100008 to "AudioMixerLiveUpdateFloat", 100009 to "AudioMixerLiveUpdateBool",
        100010 to "Polygon2D", 100011 to "void", 19719996 to "TilemapCollider2D", 41386430 to "AssetImporterLog",
        73398921 to "VFXRenderer", 76251197 to "SerializableManagedRefTestClass", 156049354 to "Grid", 156483287 to "ScenesUsingAssets",
        171741748 to "ArticulationBody", 181963792 to "Preset", 277625683 to "EmptyObject", 285090594 to "IConstraint",
        293259124 to "TestObjectWithSpecialLayoutOne", 294290339 to "AssemblyDefinitionReferenceImporter", 334799969 to "SiblingDerived", 342846651 to "TestObjectWithSerializedMapStringNonAlignedStruct",
        367388927 to "SubDerived", 369655926 to "AssetImportInProgressProxy", 382020655 to "PluginBuildInfo", 426301858 to "EditorProjectAccess",
        468431735 to "PrefabImporter", 478637458 to "TestObjectWithSerializedArray", 478637459 to "TestObjectWithSerializedAnimationCurve", 483693784 to "TilemapRenderer",
        488575907 to "ScriptableCamera", 612988286 to "SpriteAtlasAsset", 638013454 to "SpriteAtlasDatabase", 641289076 to "AudioBuildInfo",
        644342135 to "CachedSpriteAtlasRuntimeData", 646504946 to "RendererFake", 662584278 to "AssemblyDefinitionReferenceAsset", 668709126 to "BuiltAssetBundleInfoSet",
        687078895 to "SpriteAtlas", 747330370 to "RayTracingShaderImporter", 825902497 to "RayTracingShader", 850595691 to "LightingSettings",
        877146078 to "PlatformModuleSetup", 890905787 to "VersionControlSettings", 895512359 to "AimConstraint", 937362698 to "VFXManager",
        994735392 to "VisualEffectSubgraph", 994735403 to "VisualEffectSubgraphOperator", 994735404 to "VisualEffectSubgraphBlock", 1027052791 to "LocalizationImporter",
        1091556383 to "Derived", 1111377672 to "PropertyModificationsTargetTestObject", 1114811875 to "ReferencesArtifactGenerator", 1152215463 to "AssemblyDefinitionAsset",
        1154873562 to "SceneVisibilityState", 1183024399 to "LookAtConstraint", 1210832254 to "SpriteAtlasImporter", 1223240404 to "MultiArtifactTestImporter",
        1268269756 to "GameObjectRecorder", 1325145578 to "LightingDataAssetParent", 1386491679 to "PresetManager", 1392443030 to "TestObjectWithSpecialLayoutTwo",
        1403656975 to "StreamingManager", 1480428607 to "LowerResBlitTexture", 1542919678 to "StreamingController", 1571458007 to "RenderPassAttachment",
        1628831178 to "TestObjectVectorPairStringBool", 1742807556 to "GridLayout", 1766753193 to "AssemblyDefinitionImporter", 1773428102 to "ParentConstraint",
        1803986026 to "FakeComponent", 1818360608 to "PositionConstraint", 1818360609 to "RotationConstraint", 1818360610 to "ScaleConstraint",
        1839735485 to "Tilemap", 1896753125 to "PackageManifest", 1896753126 to "PackageManifestImporter", 1953259897 to "TerrainLayer",
        1971053207 to "SpriteShapeRenderer", 1977754360 to "NativeObjectType", 1981279845 to "TestObjectWithSerializedMapStringBool", 1995898324 to "SerializableManagedHost",
        2058629509 to "VisualEffectAsset", 2058629510 to "VisualEffectImporter", 2058629511 to "VisualEffectResource", 2059678085 to "VisualEffectObject",
        2083052967 to "VisualEffect", 2083778819 to "LocalizationAsset", 2089858483 to "ScriptedImporter"
    )

    fun name(classId: Int): String = names[classId] ?: "Class$classId"

    fun idOf(name: String): Int? = byName[name]

    private val byName: Map<String, Int> by lazy { names.entries.associate { it.value to it.key } }
}
