#include <jni.h>
#include <vulkan/vulkan.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <memory>
#include <new>
#include <vector>

namespace {
constexpr int kWidth = 2048;
constexpr int kRows = 128;
constexpr uint32_t kSpirv[] = {
#include "bayer.spv.inc"
};

struct Geometry {
    int32_t width, height, top, inputTop, rows, recipe;
};
struct Buffer {
    VkBuffer buffer{};
    VkDeviceMemory memory{};
    void* mapped{};
};

// Owned by one display renderer. JNI calls for a handle are serialized by the Kotlin owner.
struct Compute {
    std::atomic<bool> cancelled{false};
    VkInstance instance{};
    VkPhysicalDevice physical{};
    uint32_t family{};
    VkDevice device{};
    VkQueue queue{};
    VkDescriptorSetLayout setLayout{};
    VkPipelineLayout layout{};
    VkShaderModule shader{};
    VkPipeline pipeline{};
    VkDescriptorPool descriptorPool{};
    VkDescriptorSet set{};
    VkCommandPool commandPool{};
    VkCommandBuffer command{};
    VkFence fence{};
    Buffer input, output;

    ~Compute() {
        if (device) {
            // submit() always waits for its fence. Also cover an error after queue submission.
            vkDeviceWaitIdle(device);
            vkDestroyFence(device, fence, nullptr);
            vkDestroyCommandPool(device, commandPool, nullptr);
            vkDestroyDescriptorPool(device, descriptorPool, nullptr);
            vkDestroyPipeline(device, pipeline, nullptr);
            vkDestroyShaderModule(device, shader, nullptr);
            vkDestroyPipelineLayout(device, layout, nullptr);
            vkDestroyDescriptorSetLayout(device, setLayout, nullptr);
            for (auto* b : {&input, &output}) {
                if (b->mapped) vkUnmapMemory(device, b->memory);
                vkDestroyBuffer(device, b->buffer, nullptr);
                vkFreeMemory(device, b->memory, nullptr);
            }
            vkDestroyDevice(device, nullptr);
        }
        if (instance) vkDestroyInstance(instance, nullptr);
    }

    bool findComputeQueue() {
        uint32_t count = 0;
        if (vkEnumeratePhysicalDevices(instance, &count, nullptr) != VK_SUCCESS || !count) return false;
        std::vector<VkPhysicalDevice> devices(count);
        if (vkEnumeratePhysicalDevices(instance, &count, devices.data()) != VK_SUCCESS) return false;
        for (auto candidate : devices) {
            uint32_t n = 0;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &n, nullptr);
            std::vector<VkQueueFamilyProperties> props(n);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &n, props.data());
            for (uint32_t i = 0; i < n; ++i) {
                if (props[i].queueCount && (props[i].queueFlags & VK_QUEUE_COMPUTE_BIT)) {
                    physical = candidate;
                    family = i;
                    return true;
                }
            }
        }
        return false;
    }

    bool makeBuffer(Buffer& buffer, VkDeviceSize size, VkMemoryPropertyFlags preferred) {
        VkBufferCreateInfo info{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        info.size = size;
        info.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
        info.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        if (vkCreateBuffer(device, &info, nullptr, &buffer.buffer) != VK_SUCCESS) return false;
        VkMemoryRequirements req{};
        vkGetBufferMemoryRequirements(device, buffer.buffer, &req);
        VkPhysicalDeviceMemoryProperties memory{};
        vkGetPhysicalDeviceMemoryProperties(physical, &memory);
        const auto flags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        // Drivers may list write-combined memory first. Reading a whole preview back
        // through that type can dwarf both dispatch and the original CPU interpolation.
        for (int pass = 0; pass < 2; ++pass) {
            for (uint32_t i = 0; i < memory.memoryTypeCount; ++i) {
                const auto properties = memory.memoryTypes[i].propertyFlags;
                if (!(req.memoryTypeBits & (1u << i)) || (properties & flags) != flags ||
                    ((properties & preferred) == preferred) != (pass == 0))
                    continue;
                VkMemoryAllocateInfo allocation{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
                allocation.allocationSize = req.size;
                allocation.memoryTypeIndex = i;
                if (vkAllocateMemory(device, &allocation, nullptr, &buffer.memory) != VK_SUCCESS) continue;
                return vkBindBufferMemory(device, buffer.buffer, buffer.memory, 0) == VK_SUCCESS &&
                       vkMapMemory(device, buffer.memory, 0, size, 0, &buffer.mapped) == VK_SUCCESS;
            }
        }
        return false;
    }

    bool init() {
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName = "Indigo Observatory";
        app.apiVersion = VK_API_VERSION_1_0;
        VkInstanceCreateInfo instanceInfo{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        instanceInfo.pApplicationInfo = &app;
        if (vkCreateInstance(&instanceInfo, nullptr, &instance) != VK_SUCCESS || !findComputeQueue())
            return false;
        float priority = 1.f;
        VkDeviceQueueCreateInfo queueInfo{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        queueInfo.queueFamilyIndex = family;
        queueInfo.queueCount = 1;
        queueInfo.pQueuePriorities = &priority;
        VkDeviceCreateInfo devInfo{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        devInfo.queueCreateInfoCount = 1;
        devInfo.pQueueCreateInfos = &queueInfo;
        if (vkCreateDevice(physical, &devInfo, nullptr, &device) != VK_SUCCESS) return false;
        vkGetDeviceQueue(device, family, 0, &queue);
        if (!makeBuffer(input, VkDeviceSize(kWidth) * (kRows + 2) * sizeof(jint),
                        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) ||
            !makeBuffer(output, VkDeviceSize(kWidth) * kRows * sizeof(jint),
                        VK_MEMORY_PROPERTY_HOST_CACHED_BIT))
            return false;

        VkDescriptorSetLayoutBinding bindings[2]{};
        for (uint32_t i = 0; i < 2; ++i) {
            bindings[i] = {i, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr};
        }
        VkDescriptorSetLayoutCreateInfo desc{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        desc.bindingCount = 2;
        desc.pBindings = bindings;
        if (vkCreateDescriptorSetLayout(device, &desc, nullptr, &setLayout) != VK_SUCCESS) return false;
        VkPushConstantRange constants{VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(Geometry)};
        VkPipelineLayoutCreateInfo pipelineLayout{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        pipelineLayout.setLayoutCount = 1;
        pipelineLayout.pSetLayouts = &setLayout;
        pipelineLayout.pushConstantRangeCount = 1;
        pipelineLayout.pPushConstantRanges = &constants;
        if (vkCreatePipelineLayout(device, &pipelineLayout, nullptr, &layout) != VK_SUCCESS) return false;

        VkShaderModuleCreateInfo module{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        module.codeSize = sizeof(kSpirv);
        module.pCode = kSpirv;
        if (vkCreateShaderModule(device, &module, nullptr, &shader) != VK_SUCCESS) return false;
        VkComputePipelineCreateInfo compute{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
        compute.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
        compute.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
        compute.stage.module = shader;
        compute.stage.pName = "main";
        compute.layout = layout;
        if (vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &compute, nullptr, &pipeline) != VK_SUCCESS)
            return false;

        VkDescriptorPoolSize poolSize{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 2};
        VkDescriptorPoolCreateInfo pool{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        pool.maxSets = 1;
        pool.poolSizeCount = 1;
        pool.pPoolSizes = &poolSize;
        if (vkCreateDescriptorPool(device, &pool, nullptr, &descriptorPool) != VK_SUCCESS) return false;
        VkDescriptorSetAllocateInfo allocation{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        allocation.descriptorPool = descriptorPool;
        allocation.descriptorSetCount = 1;
        allocation.pSetLayouts = &setLayout;
        if (vkAllocateDescriptorSets(device, &allocation, &set) != VK_SUCCESS) return false;
        VkDescriptorBufferInfo buffers[2]{{input.buffer, 0, VK_WHOLE_SIZE},
                                          {output.buffer, 0, VK_WHOLE_SIZE}};
        VkWriteDescriptorSet writes[2]{};
        for (uint32_t i = 0; i < 2; ++i) {
            writes[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
            writes[i].dstSet = set;
            writes[i].dstBinding = i;
            writes[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            writes[i].descriptorCount = 1;
            writes[i].pBufferInfo = &buffers[i];
        }
        vkUpdateDescriptorSets(device, 2, writes, 0, nullptr);
        VkCommandPoolCreateInfo commands{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        commands.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        commands.queueFamilyIndex = family;
        if (vkCreateCommandPool(device, &commands, nullptr, &commandPool) != VK_SUCCESS) return false;
        VkCommandBufferAllocateInfo cmd{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        cmd.commandPool = commandPool;
        cmd.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        cmd.commandBufferCount = 1;
        if (vkAllocateCommandBuffers(device, &cmd, &command) != VK_SUCCESS) return false;
        VkFenceCreateInfo fenceInfo{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        return vkCreateFence(device, &fenceInfo, nullptr, &fence) == VK_SUCCESS;
    }

    bool submit(const Geometry& g) {
        if (vkResetCommandBuffer(command, 0) != VK_SUCCESS || vkResetFences(device, 1, &fence) != VK_SUCCESS)
            return false;
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        if (vkBeginCommandBuffer(command, &begin) != VK_SUCCESS) return false;
        // Coherent host writes are made available to the device by the queue submission.
        vkCmdBindPipeline(command, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
        vkCmdBindDescriptorSets(command, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, 1, &set, 0, nullptr);
        vkCmdPushConstants(command, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(g), &g);
        vkCmdDispatch(command, (g.width + 7) / 8, (g.rows + 7) / 8, 1);
        VkMemoryBarrier readback{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        readback.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        readback.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
        vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 1,
                             &readback, 0, nullptr, 0, nullptr);
        if (vkEndCommandBuffer(command) != VK_SUCCESS) return false;
        VkSubmitInfo submitInfo{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submitInfo.commandBufferCount = 1;
        submitInfo.pCommandBuffers = &command;
        return vkQueueSubmit(queue, 1, &submitInfo, fence) == VK_SUCCESS &&
               vkWaitForFences(device, 1, &fence, VK_TRUE, UINT64_MAX) == VK_SUCCESS;
    }
};
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_indigo_mobileobservatory_camera_VulkanBayerNative_create(JNIEnv*, jobject) {
    try {
        std::unique_ptr<Compute> c(new Compute());
        if (c->init()) return reinterpret_cast<jlong>(c.release());
    } catch (const std::bad_alloc&) {
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_indigo_mobileobservatory_camera_VulkanBayerNative_cancel(JNIEnv*, jobject, jlong handle) {
    reinterpret_cast<Compute*>(handle)->cancelled.store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_indigo_mobileobservatory_camera_VulkanBayerNative_destroy(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Compute*>(handle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_indigo_mobileobservatory_camera_VulkanBayerNative_deviceName(JNIEnv* env, jobject, jlong handle) {
    VkPhysicalDeviceProperties properties{};
    vkGetPhysicalDeviceProperties(reinterpret_cast<Compute*>(handle)->physical, &properties);
    return env->NewStringUTF(properties.deviceName);
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_indigo_mobileobservatory_camera_VulkanBayerNative_render(
    JNIEnv* env, jobject, jlong handle, jintArray raw, jintArray out, jint width, jint height, jint recipe) {
    auto* c = reinterpret_cast<Compute*>(handle);
    if (!c || !raw || !out || width <= 0 || width > kWidth || height <= 0 || height > 2048 || recipe < 0 ||
        recipe > 7 || env->GetArrayLength(raw) < width * height ||
        env->GetArrayLength(out) < width * height || env->IsSameObject(raw, out))
        return JNI_FALSE;
    for (int top = 0; top < height; top += kRows) {
        if (c->cancelled.load(std::memory_order_relaxed)) return JNI_FALSE;
        const int rows = std::min(kRows, height - top);
        const int srcTop = std::max(0, top - 1);
        const int srcEnd = std::min(height, top + rows + 1);
        env->GetIntArrayRegion(raw, srcTop * width, (srcEnd - srcTop) * width,
                               static_cast<jint*>(c->input.mapped));
        if (env->ExceptionCheck() || !c->submit({width, height, top, srcTop, rows, recipe})) return JNI_FALSE;
        env->SetIntArrayRegion(out, top * width, rows * width, static_cast<const jint*>(c->output.mapped));
        if (env->ExceptionCheck()) return JNI_FALSE;
    }
    return JNI_TRUE;
}
