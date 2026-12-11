/* The bundled Iris model uses one textured rectangle per hand-drawn cel.
 * Evaluate its parameter once per pose; the UI can then draw without a native
 * object or a render thread. Only bundled assets enter this isolated library. */
#define PURISM_CORE_STATIC
#define PURISM_CORE_IMPLEMENTATION
#include "PurismCoreBundle.h"
#include <jni.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

enum { FRAME_COUNT = 42, RECT_SIZE = 4 };

static int pose_uv(const csmModel *model, float *rect) {
    const float *opacity = csmGetDrawableOpacities(model);
    int visible = -1;
    for (int mesh = 0; mesh < FRAME_COUNT; mesh++) {
        if (opacity[mesh] == 0.0f) continue;
        if (visible >= 0 || opacity[mesh] != 1.0f) return 0;
        visible = mesh;
    }
    if (visible < 0 || csmGetDrawableVertexCounts(model)[visible] != 4 ||
        csmGetDrawableIndexCounts(model)[visible] != 6 ||
        csmGetDrawableTextureIndices(model)[visible] != 0) return 0;

    const csmVector2 *uv = csmGetDrawableVertexUvs(model)[visible];
    const csmVector2 *xy = csmGetDrawableVertexPositions(model)[visible];
    if (xy[0].X != xy[2].X || xy[1].X != xy[3].X || xy[0].Y != xy[1].Y ||
        xy[2].Y != xy[3].Y || !(xy[0].X < xy[1].X && xy[0].Y > xy[2].Y) ||
        uv[0].X != uv[2].X || uv[1].X != uv[3].X || uv[0].Y != uv[1].Y || uv[2].Y != uv[3].Y) return 0;
    rect[0] = uv[0].X;  rect[1] = 1.0f - uv[0].Y;
    rect[2] = uv[3].X;  rect[3] = 1.0f - uv[3].Y;
    return rect[0] >= 0 && rect[1] >= 0 && rect[2] <= 1 && rect[3] <= 1 &&
        rect[0] < rect[2] && rect[1] < rect[3];
}

JNIEXPORT jfloatArray JNICALL
Java_com_indigo_mobileobservatory_assistant_IrisModelFrames_nativeEvaluate(JNIEnv *env, jclass type, jbyteArray bytes) {
    (void)type;
    if (!bytes) return NULL;
    jsize size = (*env)->GetArrayLength(env, bytes);
    if (size < 64 || size > 65536) return NULL;
    void *data = NULL, *arena = NULL;
    jfloatArray result = NULL;
    if (posix_memalign(&data, 64, (size_t) size) != 0) return NULL;
    (*env)->GetByteArrayRegion(env, bytes, 0, size, data);
    if ((*env)->ExceptionCheck(env) || !csmHasMocConsistency(data, (unsigned) size)) goto finish;
    csmMoc *moc = csmReviveMocInPlace(data, (unsigned) size);
    if (!moc) goto finish;
    unsigned required = csmGetSizeofModel(moc);
    if (!required || required > 2097152 || posix_memalign(&arena, 16, required) != 0) goto finish;
    csmModel *model = csmInitializeModelInPlace(moc, arena, required);
    if (!model || csmGetDrawableCount(model) != FRAME_COUNT || csmGetParameterCount(model) != 1 ||
        strcmp(csmGetParameterIds(model)[0], "ParamIrisFrame") != 0) goto finish;
    float rects[FRAME_COUNT * RECT_SIZE];
    for (int i = 0; i < FRAME_COUNT; i++) {
        csmGetParameterValues(model)[0] = (float)i;
        csmUpdateModel(model);
        if (!pose_uv(model, rects + i * RECT_SIZE)) goto finish;
    }
    result = (*env)->NewFloatArray(env, FRAME_COUNT * RECT_SIZE);
    if (result) (*env)->SetFloatArrayRegion(env, result, 0, FRAME_COUNT * RECT_SIZE, rects);
finish:
    free(arena);
    free(data);
    return result;
}
