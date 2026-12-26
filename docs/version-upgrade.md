# Nâng mcopt lên một phiên bản Minecraft mới

Dùng cho **mỗi** lần nâng, từ bản mcopt ổn định gần nhất (bản cũ) sang bản Minecraft đích (bản mới). Tài liệu mô tả code ở 26.4.1; lần nâng nào làm bản đồ, bảng bộ đệm hay baseline thay đổi thì sửa luôn ở đây, trong cùng commit.

Mục tiêu của một lần nâng không phải là "build được". Một hook vẫn gắn được có thể đã sai: Minecraft đổi hành vi bên trong hàm mà tên hàm giữ nguyên. Vì vậy mỗi lần nâng phải chứng minh ba điều: các điều kiện mà từng tối ưu dựa vào vẫn đúng, hình không đổi, và hiệu năng so với **Minecraft gốc cùng phiên bản** không tụt.

## 1. Quy trình

1. **Chốt mốc quay lui.** Cây làm việc sạch, ghi commit và shasum của jar ổn định, giữ jar đó ngoài `metal/build/`. Tạo nhánh `mc<bản mới>`.
2. **Đổi số phiên bản.**
   - `gradle.properties`: `minecraft_version`, `loader_version`, `loom_version`, `fabric_api_version`.
   - `metal/build.gradle`: `version`.
   - `metal/src/main/resources/fabric.mod.json`: `depends.minecraft`.
   - `RELEASE-README.txt`: phiên bản game, Java, macOS.
   - `tools/bench/build.gradle`: cờ JVM, chép lại từ `arguments.jvm` trong version json của bản mới. Không tự chỉnh GC.
3. **Đọc khác biệt trước khi sửa code.** Lệnh thứ nhất tải bản mới về cache của Loom, lệnh thứ hai liệt kê mọi hook có hàm đích đổi, mất, đổi chữ ký, và mọi shader đổi:
   ```sh
   ./gradlew -p tools/bench classes
   tools/hooks 26.4.1 <bản mới>        # thêm -v để xem dòng bytecode đổi
   ```
   Đọc hết từng mục; dưới mỗi mixin có in chú thích của nó, nói nó làm gì và vì sao đúng. Cuối danh sách là các điều kiện `@relies` (mục 3) cần đọc lại. Mục ghi `mcopt's runs in its place` là chỗ code của mcopt chạy thay code game: thay đổi của game ở đó **không bao giờ** tự báo lỗi, phải chép tay sang.
4. **Sửa cho gắn được**, theo thứ tự: lớp backend (mục 3.1), section và mesh (3.2), vẽ địa hình (3.3), rồi các tối ưu CPU (3.4). Chưa tối ưu gì thêm ở bước này.
5. **Chứng minh điều kiện.** Chạy hết mục 6. Hook nào đổi hành vi thì đi theo mục 5 (giữ, chỉnh hay thiết kế lại).
6. **Đo** theo mục 7: gốc và mcopt trên bản mới, rồi đối chiếu bản cũ.
7. **Tụt ở đâu thì tìm nguyên nhân** theo mục 8.
8. **Đạt hết mục 9** thì lưu baseline mới vào mục 7.3, gắn mốc quay lui mới. Chưa đạt thì bản cũ vẫn là bản ổn định.

## 2. Một khung hình ở 26.4.1

Thứ tự gọi mà mcopt dựa vào. Bản mới đảo thứ tự ở đây là phải đọc lại các mục liên quan.

```
Minecraft.run
  [BeforePollMixin: chờ màn hình khi bật vsync]  RenderSystem.pollEvents
  Minecraft.runTick
    mỗi tick:  xử lý packet, runAllTasks
               AtlasManager.tick            hoạt ảnh texture vẽ vào atlas
               Minecraft.tick               ClientLevel.tick, ParticleEngine.tick
    MouseHandler.handleAccumulatedMovement
    Minecraft.renderFrame
      GpuSurface.acquireNextTexture
      ClientLevel.update, GameRenderer.update      camera, đồ thị che khuất, danh sách section nhìn thấy
      GameRenderer.extract
        LightmapRenderStateExtractor, LevelExtractor.extract   section bẩn được chép và xếp hàng dựng
      GameRenderer.render
        Lightmap.render
        LevelRenderer.render
          prepareChunkRenders
          pass chính: executeSolid             <- OwnTerrain.drawOpaque
                      executeClassicTransparency  <- OwnTerrain.drawTranslucent
          compileSections, uploadTerrainBuffersToGpu
        xóa depth, GuiRenderer.render
      GpuSurface.blitFromTexture
      CommandEncoder.submit                    <- MetalEncoder.submit: khung N chờ khung N-2
      GpuSurface.present
  FramerateLimiter.limitDisplayFPS             <- FramerateLimiterMixin
```

Ba điều kiện rút ra từ sơ đồ này:

- **Mỗi khung có ít nhất một `submit` giữa hai lần `drawOpaque`.** `OwnTerrain` đếm khung bằng số lần `drawOpaque`, còn GPU xong theo số lần `submit`. Vẽ địa hình hai lần trong một `submit` (camera phụ, ảnh toàn cảnh) làm bộ đệm được giải phóng sớm hơn GPU đọc xong.
- **Thế giới vẽ trước GUI, trong cùng một `submit`.** `lazyClears`, `foldColorPass`, `hoistPasses` (và `frameDepthDiscard` khi bật) trong `MetalEncoder` dựa vào việc màu và depth bị xóa đầu khung, depth bị xóa lại trước GUI.
- **Worker dựng section chạy bất cứ lúc nào**, kể cả giữa lúc render thread đang ghi lệnh.

## 3. Bản đồ hook

`tools/hooks` in bản đồ đầy đủ từ chính mã nguồn (139 mixin và accessor ở 26.4.1), nên không chép lại danh sách ở đây. Dưới đây là các nhóm quan trọng và điều kiện của chúng. Đường dẫn tính từ `metal/src/main/java/mcopt/metal/`.

**Điều kiện nằm ngoài hàm được hook thì khai báo ngay trong code dựa vào nó**, bằng `@relies` trong javadoc, để `tools/hooks` tự kiểm tra:

```java
/**
 * @relies Lớp.hàm: vì sao                                        // báo khi thân hàm đổi, hợp với chỗ chép lại logic của game
 * @relies Lớp.hàm only from Lớp.a, Lớp$Con.<init>: vì sao        // báo khi có nơi khác gọi, hoặc một nơi thôi gọi
 * @relies Lớp.trường written only from Lớp.a: vì sao             // hoặc "read only from"
 */
```

`tools/hooks 26.4.1` kiểm tra mọi hook và điều kiện trên một phiên bản (trả mã lỗi khác 0 nếu thiếu hay sai). Thêm hay sửa một tối ưu thì khai báo điều kiện của nó cùng lúc. Công cụ chỉ thấy lời gọi trong code của game, không thấy của mod khác, và không thấy luồng hay thứ tự lúc chạy: hai thứ đó vẫn phải đọc theo các bảng dưới đây.

Các hook dễ gãy nhất khi nâng, vì tên do trình biên dịch đặt hoặc nằm trong lớp ẩn danh: `lambda$addSectionsInFrustum$0`, `lambda$byDistance$0`, `lambda$static$429` (khối của `Blocks`, số đổi mỗi khi thêm khối), `Util$2`, và các `this$0` được shadow trong `mixin/own/`. Hook có `method = {…}` liệt kê nhiều hàm chỉ báo lỗi khi **không** hàm nào khớp; `tools/hooks` báo từng hàm thiếu.

### 3.1 Backend Metal

| | |
|---|---|
| File | `MetalBackend`, `MetalDevice`, `MetalEncoder`, `MetalRenderPass`, `MetalPipeline`, `MetalBuffer`, `MetalTexture`, `MetalSampler`, `MetalSurface`, `MetalTransientMemory`; native `mcmetal.m`. Hook: `mixin/PreferredGraphicsApiMixin` |
| Dựa vào | Các interface `com.mojang.renderpearl.backend.api.*`; pipeline đưa xuống dạng SPIR-V; `map` không đồng bộ (như backend Vulkan); lệnh ghi theo thứ tự, một `submit` cho một khung; pass sau được đọc đầu ra pass trước |
| Thứ tự | `createRenderPass` … `close`, sao chép và xóa ở ngoài pass, `submit`, `present` |
| Luồng | Chỉ render thread ghi lệnh; pipeline biên dịch ở luồng mà game gọi. `Preload` chỉ nạp lớp ở luồng nền |
| Vòng đời | Mục 4 |
| Chứng minh | Biên dịch được (interface đổi là lỗi biên dịch); Metal validation; so ảnh |

### 3.2 Section và mesh

| Nhóm | File, hook | Dựa vào hành vi nào của Minecraft | Luồng | Chứng minh |
|---|---|---|---|---|
| Dựng mesh riêng | `own/OwnMesher`, `OwnBlockRenderer`, `OwnRegion`, `OwnQuads`, `OwnFrapi`; `mixin/ownmesh/OwnMeshCompilerMixin` (thay cả `SectionCompiler.compile`) | Chép lại nguyên logic `compile`: lớp nào vẽ, AO, ánh sáng, màu, chất lỏng, block entity, `VisGraph`. Không khối nào đọc xa hơn 2 khối ngoài section, ánh sáng không quá 1 khối. Ánh sáng không đổi giữa một lần dựng | Worker | `tools/hooks -v` cho `SectionCompiler`, `ModelBlockRenderer`, `FluidRenderer`, `BlockModelLighter`; so ảnh, có nước, kính, lá, khối có mô hình của mod |
| Đưa mesh vào arena | `mixin/own/OwnRenderSectionMixin`: `addSectionBuffersToUberBuffer`, `setSectionMesh`, `reset`, `releaseSectionMesh` | `doTask` gọi `compile` → `new CompiledSectionMesh` → `addSectionBuffersToUberBuffer` từng lớp → `checkSectionMesh` → `setSectionMesh`, trên **cùng một worker**. Section có `index` cố định trong `ViewArea`. Mọi mesh bị thay đều qua `releaseSectionMesh` | Worker ghi, render thread công bố | Phiên đầu bay qua nhiều chunk; log `mcopt-own reset` phải về `arena … -> 0.0`; `orphans swept` không tăng đều |
| Hủy dựng dở | `own/OwnLife`; `mixin/own/OwnIntLifeTaskMixin`, `OwnIntLifeSectionMixin`, `OwnIntSectionTaskAccess` | `reset` hủy tác vụ rồi mới đổi mesh, khóa của dispatcher là khóa vào lại được | Worker và render thread, dưới khóa của dispatcher | Bay nhanh qua lại, đổi chiều không gian, F3+A: không có mảnh địa hình cũ nằm lại |
| Hàng đợi dựng | `cpu/SectionQueue`, `mixin/cpu/SectionQueueMixin` (thay `add`, `poll`, `size`, `clear`) | Thứ tự ưu tiên của `SectionTaskDynamicQueue` theo khoảng cách tới camera; task bị hủy được bỏ khi lấy ra | Mọi luồng, dưới monitor của hàng đợi | `tools/hooks -v`; tốc độ hiện chunk (mục 7) |
| Hạn mức section mỗi khung | `mixin/cpu/SectionBudgetMixin` trên `LevelExtractor.extract` | Section không được nhận vẫn **bẩn** và được xét lại khung sau, gần trước xa sau; `hasAllNeighbors` là lời gọi cuối trước khi nhận | Render thread | Khung khựng khi bay, và `caught up s` không tăng so với gốc |
| Danh sách nhìn thấy | `own/OwnVisible`, `OwnIntListsMixin`, `cpu/FogOcclusion` | `addSectionsInFrustum` là chỗ duy nhất thêm vào danh sách; `clearVisibleSections` là chỗ duy nhất xóa; hết sương mù thì không thấy gì | Render thread | So ảnh ở mép sương mù; block entity vẫn hiện (rương, bảng, cờ) |

### 3.3 Vẽ địa hình (`OwnTerrain`, `OwnFrag`, `own/terrain.metal`)

| Nhóm | Dựa vào | Chứng minh |
|---|---|---|
| Thay lệnh vẽ: `mixin/own/OwnLevelRendererMixin` trên `executeSolid`, `executeClassicTransparency` | `ChunkSectionsToRender.renderGroup` được gọi trong pass chính đang mở, với ma trận chiếu, sương mù và uniform chung đã đặt trong `RenderSystem`; độ trong suốt cải tiến thì mcopt để game tự vẽ lớp trong suốt | So ảnh; bật và tắt độ trong suốt cải tiến |
| Công thức shader: `resources/mcopt/own/terrain.metal` chép lại `core/terrain.*` của game | Sương mù, lightmap, ngưỡng cutout, mờ dần khi chunk hiện | `tools/hooks` liệt kê shader đổi: `core/terrain.*`, `include/fog.glsl`, `include/chunksection.glsl`, `include/terrainglobals.glsl`, `include/sample_lightmap.glsl` đổi là phải sửa tay; so ảnh |
| Vẽ lại danh sách cũ: `own/OwnCullKeep` | Bảng section không đổi (`setSlot` là chỗ ghi duy nhất, tăng `version`), cùng section camera, cùng sương mù, camera lệch ít hơn `reach` | So ảnh khi di chuyển; tắt bằng `-Dmcopt.own.frag.cullKeep=false` |
| Che khuất theo đơn vị (`uocc`), giữ tối đa 4 ms (`uoccHoldUs`) | Khối đặc không bao giờ để lộ phía sau; depth của pass chính còn nguyên giữa hai pha | So ảnh có và không `-Dmcopt.own.frag.uocc=false`; không đúng tuyệt đối trong 4 ms, có nút tắt trong màn hình Video |
| Sắp xếp lớp trong suốt: `OwnTopo`, `OwnSplit`, `mixin/own/OwnTStaticMixin` | Game sắp theo tâm quad và gọi `scheduleResort` khi camera đổi vị trí tương đối | So ảnh kính màu cạnh nước, tấm kính ngập nước |
| Hoạt ảnh atlas: `AnimOnePass`, `AnimVisible`, `AnimCopy` | `AtlasManager.tick` chạy trước khi vẽ khung; `AnimationState` tiến khung mỗi tick dù không vẽ | Nhìn nước, lửa, dung nham và vật phẩm phát sáng sau khi quay đi rồi quay lại |

Tất cả các mục trên chạy ở render thread; phần chọn quad chạy trong kernel trên GPU, ghi vào danh sách riêng của khung đó.

### 3.4 Tối ưu CPU trong khung và tick (`cpu/`, `mixin/cpu/`)

| Nhóm | Dựa vào | Chứng minh |
|---|---|---|
| Ghi đỉnh nhanh: `FastCube`, `FastItems`, `FastParticles`, `FastText`, `DecalVertex`, `MatrixVertexMixin`, `IntrinsicsBufferBuilderMixin`, `ShadowVertexMixin` | Bố cục byte của `BufferBuilder` và `VertexFormat` (thứ tự phần tử, độ lệch, màu ABGR), thứ tự bốn góc của quad | Định dạng đỉnh đổi thì phải sửa độ lệch. So ảnh: kho đồ, chữ, hạt, bóng, vết nứt khi đập khối |
| Bộ đệm theo khung: `StagedDirectMixin`, `StagedKeepMixin` | `StagedVertexBuffer` chỉ phát ra bộ đệm GPU đã dùng xong; hai lời gọi trong `endFrame` đúng thứ tự (`forEach` đóng, `clear` thứ hai) | Metal validation; nhiều thực thể, vật phẩm và GUI cùng lúc |
| Hạt: `ParticleMove`, `mixin/cpu/ParticleMoveMixin`, `ParticleMoveTickMixin` | Trong một `ParticleEngine.tick` không khối nào đổi, nên câu trả lời nhớ được tới hết tick; hạt chỉ va vào khối, và duyệt đúng những ô mà `BlockCollisions` duyệt | Đọc `Particle.move`; mưa, tuyết và lá rơi dừng đúng trên mặt khối |
| Lưới section: `SectionRing`, `mixin/cpu/SectionRingMixin` | Sau khi tạo, chỉ `RotatingSectionStorage.repositionCenter` gọi `setSectionNode`; một ô giữ nguyên section chừng nào cột chunk của nó còn trong tầm | `tools/hooks` (`@relies`); bay qua lại và dịch chuyển xa: không thiếu, không lặp chunk |
| Màu và hình: `TintCache`, `QuadShape`, `BiomeColorMixin`, `AnimAll` | Màu chỉ phụ thuộc khối, vị trí và biome; bảng màu chỉ đổi khi nạp lại tài nguyên | Đổi gói tài nguyên trong game; so ảnh ở ranh giới biome |
| Khởi động: `Startup`, `mixin/startup/*`, `Preload` | Thứ tự khởi tạo của `Blocks`, `Bootstrap`, `Main` | `-Dmcopt.startup.blockCache=digest` và `parallel-digest` phải in cùng một giá trị |
| Nhịp khung: `FrameWait`, `FramerateLimiterMixin`, `BeforePollMixin`, `EdgeCap`, `Qos`, `mixin/qos/*` | Hạn khung tính từ lúc lần chờ trước kết thúc; tên và cách tạo luồng `Worker-Main` | Giới hạn 60, 120 và không giới hạn; vsync bật và tắt |
| Mod khác: `MinimapReuseMixin` (Xaero), `DynLightMixin` (LambDynamicLights), `IndigoAoMixin`, `OwnFrapi` | Code nội bộ của phiên bản mod đang dùng. Mixin vào lớp của mod khác chỉ được bật khi lớp đó có mặt (`CpuMixinPlugin.present`), nếu không game văng lúc khởi động | Nâng mod cùng lúc; chạy có đủ mod và chạy không mod nào (`MODS=0`) |

## 4. Bộ đệm Java/Metal: ai được đổi, bao giờ được giải phóng

Quy tắc gốc: `MetalEncoder.submit` để tối đa `mcopt.metal.inFlight` khung (2) trên GPU. `retire(khung)` chờ command buffer của khung đó xong rồi mới chạy các việc hoãn. `OwnTerrain.FRAMES = max(3, inFlight + 1)`: việc đưa vào `later()` ở khung F chạy ở đầu khung F + 3, khi mọi khung có thể đọc bộ đệm đã xong. Arena, bản ghi và bảng section là bộ đệm dùng chung *untracked* (`OwnNative.buffer(…, true)`): Metal không tự canh thứ tự CPU ghi, GPU đọc, nên sai quy tắc này không báo lỗi mà ra hình rác hoặc `submit failed`. Danh sách vẽ và dấu nhìn thấy là bộ đệm riêng của GPU, có theo dõi: Metal lo thứ tự giữa các lệnh, còn việc giải phóng vẫn theo quy tắc trên.

| Bộ đệm | Ai ghi | Được đổi khi | Được giải phóng khi |
|---|---|---|---|
| `MetalBuffer` của game | CPU qua `map`; GPU qua copy | Ghi thẳng khi `idle` (khung cuối dùng nó đã xong). Còn đang dùng thì `rename()` sang vùng nhớ khác, trừ khi ai đó đang giữ `map` | `close()` → `releaseLater`: sau khi khung hiện tại xong |
| `MetalTransientMemory` | CPU, trong khung | Mỗi `submit` lấy khối mới | Khối quay lại vòng sau khi GPU xong `submit` đó |
| **Arena** (quad của mọi section) | Worker, dưới `arenaLock` đọc, **chỉ vào phần vừa cấp** (`allocLocked`) | Phần đã công bố không bao giờ bị ghi đè. Lớn lên: `growArena` làm vùng mới ở luồng `mcopt-arena`, chép, rồi đổi con trỏ dưới khóa ghi; phần cấp trong lúc chép nằm trong `growLog` và được chép lại | Từng phần: `release` → `later`. Vùng cũ: `releaseQueue` → `later` → trả ở luồng nền |
| **Bản ghi** (`recBuffer`) | Render thread khi xử lý sự kiện công bố | `growRecs`: vùng mới, chép, đổi con trỏ; vùng cũ vào `later` | `later`, sau 3 khung |
| **Danh sách vẽ** (`rLists`, `rTested`, `rFat`; `lists`, `listsB`, `tList` trong `OwnFrag`) | GPU, mỗi khung | Đổi cỡ ở `beginFrame` (`growLists`), trước khi ghi lệnh nào của khung | `later` |
| `growAhead`: cặp gấp đôi làm trước | `OwnNative.prepare` ở luồng `mcopt-arena`, đã nằm sẵn trong bộ nhớ GPU | Chỉ thay vào ở `beginFrame`, khi luồng nền đã xong | Không ai lấy: `dropPrepared` trong `endAhead` |
| Bảng section (`master` → `tables[k]`) | Render thread ghi `master`; `beginFrame` chép ô bẩn sang bản của khung k = khung % `FRAMES` | Chỉ ghi bản của khung hiện tại | `growSlots` → `later` |
| Dấu nhìn thấy (`prevVis`, `curVis`, `occVis`) | GPU, khung sau đọc | Đổi vai mỗi khung | `later` |
| Residency set chung (`mc_res_*`) | Mọi luồng, dưới `resLock` | `commit` **chặn** tới khi phần mới nằm trong bộ nhớ GPU: bộ đệm lớn phải vào set riêng trước (`mco_buffer_ready`, `mco_buffer_mapped`) | `mc_res_release`: chờ command buffer cuối thả ra |

Hai chỗ duy nhất được giải phóng ngay, và lý do:

- `disposeAll` (rời world, đổi chiều không gian, nạp lại tài nguyên): gọi `endAhead`, rồi `MetalBridge.waitIdle` để **mọi khung đã nộp** xong, sau đó mới `runDeferredNow` và thay arena.
- Vùng nhớ `growArena` làm ra nhưng không dùng tới: chưa từng gắn vào lệnh nào.

Khi nâng phiên bản, kiểm lại: `SectionRenderDispatcher.dispose` và `LevelExtractor.setLevel(null)` còn được gọi **ngoài** lúc vẽ; `submit` còn đúng một lần mỗi khung; không có chỗ mới nào giữ `RenderSection` hay `SectionMesh` sau khi thả.

## 5. Dùng chung và nối vào game

Ranh giới hiện tại, chưa tách thành module:

- **Độc lập với Minecraft, giữ nguyên khi nâng:** native `mcmetal.m`, `mcown.m`, `mcmouse.m`; `Native`, `OwnNative`, `RawMem`, `FrameWait`; thuật toán thuần: `OwnAlloc`, `OwnCullKeep`, `OwnSplit`, `OwnTieGroups`, `OwnArenaSizing`; kernel chọn quad trong `terrain.metal`; bộ đo `tools/bench` (chỉ dùng lớp của game, không dùng gì của mcopt).
- **Phụ thuộc kiểu dữ liệu của game, thuật toán giữ được:** `OwnTerrain`, `OwnFrag`, `OwnTopo`, `OwnQuads`, `OwnRegion`. Chỗ chạm game là tham số vào: `CameraRenderState`, `RenderSection.index`, `ChunkSectionLayer`, `RenderSystem`, định dạng đỉnh BLOCK.
- **Điểm nối, nơi thay đổi của game phải dừng lại:** `mixin/**`, `MetalBridge` (từ địa hình sang encoder), `MetalBackend`/`MetalDevice` (interface của renderpearl), phần thân shader chép từ game.

Khi sửa cho bản mới: sửa ở điểm nối trước. Chỉ sửa thuật toán khi điều kiện của nó không còn đúng, và khi đó ghi điều kiện mới vào mục 3 hoặc 4. Không thêm nhánh theo phiên bản vào phần dùng chung: mỗi nhánh git phục vụ một phiên bản game.

**Khi game đổi hành vi ở một hook**, đừng chuyển thẳng code cũ sang:

1. Đo bản gốc của phiên bản mới ở đúng đường đó. Lấy mẫu ngăn xếp bằng `jcmd <pid> JFR.start` trong lúc một lượt `tools/bench/launch` đang chạy, hoặc Instruments (Time Profiler cho CPU, Metal System Trace cho GPU).
2. So với bản gốc cũ: đường này còn nóng không, nóng vì cùng lý do không?
3. Quyết định:
   - **Giữ** nếu điều kiện còn đúng và phần tiết kiệm còn đo được.
   - **Chỉnh** nếu game đổi dữ liệu nhưng hình dạng công việc như cũ: đổi điểm nối, giữ thuật toán.
   - **Thiết kế lại** nếu game đã tự làm việc đó, đã chuyển nó sang luồng khác, hoặc đường nóng đã nằm chỗ khác. Bỏ tối ưu cũ nếu bản gốc nay nhanh bằng.
4. Ghi quyết định và số đo cạnh khóa của nó trong `resources/mcopt/profiles/indie.properties`.

## 6. Kiểm tra điều kiện

Theo thứ tự, dừng ở bước hỏng đầu tiên. Chuẩn bị một lần: chép `tools/bench/config.example` thành `tools/bench/local/config` và để world, mod, `options.txt` vào `tools/bench/local/` (git bỏ qua thư mục này).

```sh
# 1. Hook: đọc hết khác biệt
tools/hooks <bản cũ> <bản mới> -v
tools/hooks <bản mới>                 # sau khi sửa: không còn hook thiếu hay điều kiện sai

# 2. Mọi mixin gắn được, kể cả lớp chưa nạp (phải in "audit: every mixin applied")
./gradlew :metal:build
tools/bench/launch audit mcopt first -Dbench.audit=true
MODS=0 tools/bench/launch audit-alone mcopt first -Dbench.audit=true   # không mod nào khác: mixin vào mod vắng mặt làm game văng

# 3. Metal validation trong lúc bộ đệm phải lớn lên (phiên đầu, không nhớ cỡ nào)
VALIDATE=1 tools/bench/launch validate mcopt first

# 4. Hình: gốc, gốc lần hai để làm đối chứng, và mcopt, thời gian trong game đứng yên
for r in plain:plain plain2:plain mcopt:mcopt; do MODS=0 tools/bench/launch shot-${r%:*} ${r#*:} again -Dbench.phases=shot; done
java tools/bench/Compare.java tools/bench/local/results/shot-{plain,plain2,mcopt}
#    lần nữa với các khác biệt cố ý tắt hết: phần còn lại phải gần bằng đối chứng
MODS=0 tools/bench/launch shot-exact mcopt again -Dbench.phases=shot -Dmcopt.own.mesh.aoInset=false -Dmcopt.own.mesh.leafCore=false \
  -Dmcopt.cpu.fluidSmooth=false -Dmcopt.cpu.fluidCull=false -Dmcopt.own.mesh.tSplit=false -Dmcopt.own.mesh.tTopo=false \
  -Dmcopt.own.mesh.tPlanes=false -Dmcopt.own.int.animVisible=false -Dmcopt.own.frag.uoccHoldUs=0
java tools/bench/Compare.java tools/bench/local/results/shot-{plain,plain2,exact}

# 5. Bật tắt tay, vì chưa có kịch bản tự động: F3+A, F3+T, đổi chiều không gian, thoát ra vào lại,
#    đổi khoảng nhìn, toàn màn hình, độ trong suốt cải tiến, gói tài nguyên
```

Đạt khi: không có `submit failed`, `Mixin apply … failed`, dòng lỗi validation hay ngoại lệ trong log; ảnh `shot-exact` khác gốc gần bằng ảnh đối chứng (mức ở 26.4.1: mục 7.3), và phần khác thêm của `shot-mcopt` là các khác biệt cố ý, người xem lại xác nhận trên `DIFF-*.png`.

## 7. Benchmark

### 7.1 Lệnh

```sh
tools/bench/series base 3 plain mcopt                          # có đủ mod: gốc và mcopt xen kẽ, 3 vòng, mỗi vòng phiên đầu + phiên sau
tools/bench/series old 3 đường/dẫn/jar-ổn-định.jar             # bản mcopt cũ, ở checkout của phiên bản cũ
tools/bench/summary base-plain-first base-plain-again base-mcopt-first base-mcopt-again
MODS=0 tools/bench/launch thu mcopt first -Dbench.phases=spin  # một lượt lẻ
```

`plain` là Minecraft gốc với đúng các mod đó, không có mcopt. Mỗi lượt khoảng một phút, chơi trên một bản chép mới của world. Các bản được chạy xen kẽ vì máy có lúc nhanh lúc chậm; chỉ so các lượt cùng loạt.

Trong lúc đo: cắm điện, không mở game khác, không chạy việc nặng, đóng IDE và trình duyệt (chúng dùng thêm 1–2 nhân là `join s` tăng 1–3 giây), cửa sổ game ở trước (dòng kết quả phải ghi `focus true`).

### 7.2 Kịch bản

| Pha | Kịch bản | Đo gì |
|---|---|---|
| `join` | Từ tick đầu trong world tới khi section cuối trong tầm nhìn đã vẽ | tốc độ hiện chunk khi vào. `-Dbench.phases=join` chỉ đo pha này, `-Dbench.title=8` mở world từ màn hình chính, `-Dbench.trace=true` in dòng thời gian và CPU từng nhóm luồng |
| `walk` | Đi 0,216 khối/tick (tốc độ đi bộ) trong 200 tick qua làng, nhìn hơi lên, nhiều lá cây | khung hình lúc chơi thường |
| `fly` | Bay 1,5 khối/tick (30 khối/giây) trong 200 tick ở độ cao 110, chunk mới vào liên tục | khung khựng; `chunks behind %`: phần tick còn section chưa vẽ; `caught up s`: bao lâu sau khi dừng thì đủ |
| `spin`, `still` | Quay 90 độ/giây, đứng yên | tùy chọn |

`first` là phiên đầu: xóa những gì mcopt nhớ trong thư mục game (`mcopt-cache`, `config/mcopt.properties`). `again` là lần vào sau, giữ nguyên.

Cấu hình của baseline: M2 Pro (16 nhân GPU, 16 GB), macOS 27.4, trong cửa sổ, vùng vẽ 3024×1756 (dòng `join` in cỡ thật; macOS thu cửa sổ lại cho vừa màn hình 3024×1964); khoảng nhìn 18, mô phỏng 10, vsync tắt, không giới hạn fps, lá trong suốt bật, độ trong suốt cải tiến tắt, mipmap 4, hòa màu biome 2; cờ JVM mặc định của launcher; `-Dmcopt.edgeCap=false` để số không bị chặn theo nhiệt. Mod đi kèm: BadOptimizations 3.0.2, Clumps 26.4.1.1, Fullbright, ImmediatelyFast 1.18.0, ScalableLux 0.3.0-alpha.0.11, Alternate Current 1.9.0, AppleSkin 3.0.10, C2ME 0.4.2-alpha.0.175, Cloth Config 26.4.173, EntityCulling 1.12.3, Fabric API 0.170.1, FerriteCore 9.0.0, LambDynamicLights 4.14.1, Lithium 0.27.1, MoreCulling 1.10.0-beta.1, NotEnoughAnimations 1.12.8, 3D Skin Layers 1.12.0, Xaero's Minimap 26.6.4.

### 7.3 Baseline 26.4.1

Đo ngày 2026-12-24, jar của commit `c5f5911`, có đủ mod, 3 lượt mỗi ô, 12 lượt xen kẽ trong một loạt, mọi lượt `focus true`, không `submit failed`. Mỗi ô là giá trị giữa (nhỏ nhất – lớn nhất); thời gian tính bằng ms trừ khi ghi khác.

| `walk` | Gốc, phiên đầu | Gốc, phiên sau | mcopt, phiên đầu | mcopt, phiên sau |
|---|---|---|---|---|
| fps trung bình | 119 (119–119) | 119 (119–119) | 1067 (1049–1079) | 1033 (1028–1057) |
| 1% low, fps | 72 (69–74) | 72 (69–72) | 231 (200–260) | 222 (201–224) |
| 0,1% low, fps | 39 (37–44) | 42 (42–45) | 118 (62–145) | 106 (102–112) |
| p99 | 11,3 (11,2–11,5) | 11,2 (11,2–11,5) | 3,1 (2,9–3,4) | 3,3 (3,2–3,4) |
| p99,9 | 15,4 (15,3–17,2) | 17,2 (17,2–18,9) | 5,2 (4,8–6,5) | 6,2 (6,0–7,2) |
| khung tệ nhất | 25,7 (22,7–27,3) | 23,6 (22,4–24,0) | 15,2 (13,7–45,8) | 19,3 (17,6–24,6) |
| số khung trên 16,7 ms | 1 (1–2) | 2 (2–2) | 0 (0–3) | 1 (1–1) |
| `chunks behind %` | 13 (13–14) | 13 (13–14) | 15 (14–16) | 20 (15–20) |

| `fly` | Gốc, phiên đầu | Gốc, phiên sau | mcopt, phiên đầu | mcopt, phiên sau |
|---|---|---|---|---|
| fps trung bình | 111 (111–111) | 111 (111–111) | 672 (669–673) | 669 (660–672) |
| 1% low, fps | 49 (47–51) | 47 (46–48) | 182 (164–197) | 184 (160–189) |
| 0,1% low, fps | 16 (14–19) | 15 (14–19) | 68 (64–106) | 104 (93–123) |
| p99 | 14,4 (14,4–14,7) | 15,3 (14,4–15,6) | 4,0 (3,9–4,2) | 4,3 (4,1–4,5) |
| p99,9 | 22,8 (22,2–23,0) | 20,5 (20,5–23,9) | 7,0 (6,6–7,4) | 8,0 (6,3–8,9) |
| khung tệ nhất | 60,7 (52,4–70,3) | 64,8 (52,0–70,4) | 49,0 (15,0–49,1) | 12,4 (11,5–12,7) |
| số khung trên 16,7 ms | 4 (3–4) | 4 (4–8) | 1 (0–1) | 0 (0–0) |
| `chunks behind %` | 31 (31–37) | 34 (34–39) | 36 (34–36) | 36 (29–40) |
| `caught up s`, giây | 0,14 (0,10–0,15) | 0,09 (0,05–0,10) | 0,10 (0,05–0,10) | 0,10 (0,05–0,40) |

| `join` | Gốc, phiên đầu | Gốc, phiên sau | mcopt, phiên đầu | mcopt, phiên sau |
|---|---|---|---|---|
| `join s`, giây | 3,88 (3,61–3,94) | 3,89 (3,65–3,90) | **4,43** (4,09–4,99) | **4,69** (4,23–4,71) |

Đọc bảng này:

- Frametime và khung khựng của mcopt thấp hơn gốc ở cả hai pha, trừ một khung 46–49 ms còn gặp ở phiên đầu.
- **Hiện chunk khi vào world chậm hơn gốc khoảng 0,5–0,8 giây** khi world mở thẳng từ lúc khởi động (cách đo của bảng). Mở từ màn hình chính như khi chơi (`-Dbench.title=8`, 5 lượt xen kẽ, máy yên): mcopt 4,38 giây (4,22–4,62), gốc 4,24 (4,06–4,26). Xem mục 10.
- Hình, đo riêng với `MODS=0`: tỉ lệ điểm ảnh lệch quá 2/255 giữa hai lần chạy bản gốc là 0,15–0,62%; mcopt mặc định 1,4–6,0%, gần hết do ánh sáng mượt tốt hơn và lõi lá; tắt các khác biệt cố ý thì còn 0,34–0,48%, là vài điểm ảnh ở mép cỏ.

### 7.4 Còn thiếu

- **World không nằm trong repo** (là world cá nhân). Số ở trên chỉ tái hiện được trên máy có bản chụp đó ở `tools/bench/local/world`; máy khác phải tự lấy baseline cho cả hai bản với world của mình.
- **Bản gốc bị giữ ở nhịp màn hình (120 Hz)** dù vsync tắt, nên fps trung bình và p50 của nó không phải giới hạn thật. So bằng p99, p99.9, khung khựng và tốc độ hiện chunk. Chưa rõ do MoltenVK hay do cách game cấu hình surface.
- **Cache shader của driver** không bị xóa ở `first` (nó dùng chung với game đang chơi thật), nên lần chạy đầu tiên sau khi cài macOS hay đổi pipeline chưa được đo.
- **Chunk phải sinh mới** (chưa có trên đĩa) chưa có kịch bản riêng: `fly` chủ yếu nạp chunk đã lưu.
- **Server nhiều người, đổi chiều không gian, nạp lại tài nguyên**: chỉ kiểm bằng tay.
- **Thời gian GPU mỗi khung** không có trong `tools/bench`; dùng Metal System Trace của Instruments khi nghẽn ở GPU.
- **Độ trễ chuột tới màn hình** chưa có cách đo lặp lại được trong repo.

## 8. Khi tụt hiệu năng

Log chỉ còn lỗi và những phần tự tắt ngoài dự kiến. Muốn xem phần nào đang bật, cỡ bộ đệm và các số đếm: `mcopt.log=true` trong `config/mcopt.properties` hoặc `-Dmcopt.log=true`.

1. Chạy lại một loạt xen kẽ để chắc rằng không phải máy đang ở lúc chậm.
2. Khoanh vùng: pha nào tụt, p50 hay p99.9, phiên đầu hay phiên sau.
3. Tắt từng tối ưu liên quan, mỗi lần một cái, bằng `-D` (thắng cả `config/mcopt.properties`):

   | Triệu chứng | Thử tắt |
   |---|---|
   | p50 tăng khi đứng yên hoặc quay | `mcopt.own.frag.uocc`, `mcopt.own.frag.cullKeep`, `mcopt.own.frag.uoccHoldUs=0`, `mcopt.own.mesh.leafCore` |
   | Khựng khi bay hoặc đi | `mcopt.cpu.sectionBudgetUs=0`, `mcopt.cpu.sectionQueue`, `mcopt.own.arena.remember`, `mcopt.cpu.stagedKeep=0` |
   | Khựng đều mỗi 50 ms (theo tick) | `mcopt.own.int.animOnePass`, `mcopt.own.int.animVisible`, `mcopt.cpu.particleMove` |
   | Tụt khi mở kho đồ, nhiều chữ, minimap | `mcopt.metal.hoistPasses`, `mcopt.metal.foldColorPass`, `mcopt.cpu.stagedDirect`, `mcopt.cpu.text`, `mcopt.cpu.minimapReuse` |
   | Hiện chunk chậm | `mcopt.own.mesh.region`, `mcopt.own.mesh.ao`, `mcopt.cpu.sectionBudgetUs=0` |
   | Lỗi hình | `mcopt.own=false` (game tự vẽ địa hình), rồi chia đôi các khóa `mcopt.own.*` |
   | Không rõ | `mcopt.profile=none` (không tối ưu nào, chỉ backend Metal), rồi chia đôi `indie.properties` |

   ```sh
   tools/bench/series no-uocc 3 mcopt -- -Dmcopt.own.frag.uocc=false
   ```
4. Tắt mà hết tụt: đọc lại điều kiện của tối ưu đó ở mục 3, profile đường của nó trên bản mới, rồi quyết định như mục 5.
5. Tắt hết vẫn tụt so với gốc: nghi backend (mục 3.1); so Metal System Trace của hai bản.

## 9. Tiêu chí hoàn tất

So trên cùng loạt, cùng điều kiện, ít nhất 3 vòng, lấy giá trị giữa.

| | So với Minecraft gốc cùng phiên bản | So với mcopt ổn định cũ |
|---|---|---|
| p99, p99.9 (`walk`, `fly`) | thấp hơn, cả phiên đầu lẫn phiên sau | giá trị giữa không cao hơn quá 10% (p99) và 20% (p99.9), hoặc giải thích được bằng thay đổi của bản gốc |
| Khung khựng: số khung trên 16,7 ms, khung tệ nhất | không nhiều hơn | không nhiều hơn |
| Hiện chunk: `join s`, `chunks behind %`, `caught up s` | không chậm hơn (`join s` ở 26.4.1 chưa đạt, mục 7.3) | không chậm hơn quá 10% |
| Hình | mục 6 đạt | không có khác biệt mới |
| Metal validation | không lỗi ở phiên đầu và phiên sau | |
| Log | không `submit failed`, không ngoại lệ, không cảnh báo mới của mcopt | |

Các ngưỡng trên lấy từ độ lệch giữa những lượt lặp của baseline: p99 lệch tới khoảng 10% so với giá trị giữa, p99.9 tới 20–25%, `join s` tới 13%, fps trung bình 2%. Khung tệ nhất nhảy từ 14 tới 46 ms giữa các lượt giống hệt nhau, nên chỉ kết luận từ nó khi nhiều lượt cùng cho thấy. Kết quả nằm sát ngưỡng thì chạy thêm vòng; đổi máy thì lấy lại các mức này.

Đạt hết thì: cập nhật mục 7.3 và cấu hình ở 7.2, sửa các bảng ở mục 2–4 theo code mới, chạy `tools/release`, gắn tag ở máy, và giữ jar cùng commit của bản cũ làm **mốc quay lui** cho tới khi bản mới qua ít nhất một buổi chơi thật. Quay lui là đặt lại jar cũ cùng instance của phiên bản game cũ; không hạ phiên bản một world đã mở bằng bản mới.

## 10. Việc biết trước cho lần nâng tới

- **Đã sót ở lần nâng 26.3 → 26.4.1**, chỉ thấy khi đọc lại từng mục `code changed` của `tools/hooks`. Cả hai vẫn gắn được và không báo lỗi gì:
  - `DirectionNearestMixin` giữ giá trị khởi đầu của 26.3 (`Float.MIN_VALUE`, nay là âm vô cực), nên vectơ 0 cho NORTH thay vì DOWN.
  - Mixin bỏ vùng chép sau khi dựng thành thừa: `CompileTask.complete()` của 26.4 đã tự nhả tác vụ. Đã gỡ.
- **Vào world hiện đủ chunk chậm hơn gốc** (mục 7.3). `-Dbench.trace=true` cho thấy chunk về chậm chứ không phải dựng chậm: hàng đợi dựng gần như trống, cả 10 nhân đều kín, JIT của Java dùng khoảng 4 nhân, các luồng nạp chunk 2–3 nhân. Đã thử, không giữ cách nào:
  - Nâng QoS của các luồng nạp chunk trong lúc vào world: không nhanh hơn (4,91 giây so với 4,64 khi tắt, 4 lượt).
  - Chạy nóng bộ dựng mesh trên địa hình mẫu ở màn hình chính: không rõ lợi (4,29 so với 4,38, có lượt 5,74; 5 lượt). Gặp world thật, nhiều hàm vẫn bị biên dịch lại.
  - Giới hạn 120 fps lúc vào world: 4,14 so với 4,38 (5 lượt), lợi nhỏ hơn độ lệch giữa các lượt, đổi lại fps mấy giây đầu bị giữ ở 120.
  - Bỏ hạn mức section mỗi khung (`-Dmcopt.cpu.sectionBudgetUs=0`): không nhanh hơn (4,52 giây, 1 lượt).
- **Đừng thêm `-XX:CICompilerCount=8`:** fps 5 giây đầu cao hơn, nhưng chunk hiện đủ chậm hơn khoảng 1,3 giây (6,23 so với 4,95, 4 lượt).
- **Một khung 46–49 ms ở phiên đầu** (3 trong 6 pha đo) chưa rõ nguyên nhân.
