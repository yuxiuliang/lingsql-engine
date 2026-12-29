<script setup lang="ts">
import {computed, nextTick, onMounted, reactive, ref, shallowRef, watch} from 'vue';
import {ElMessage} from 'element-plus';
import {fetchMenus, MenuView} from '@/api/auth';
import {
  ExperiencePolicyRequest,
  ExperiencePolicyView,
  fetchExperiencePolicy,
  fetchUsers,
  saveExperiencePolicy,
  UserView
} from '@/api/rbac';
import {useAuthStore} from '@/store/auth';

const authStore = useAuthStore();
const loading = shallowRef(false);
const saving = shallowRef(false);
const menuLoading = shallowRef(false);
const usersLoading = shallowRef(false);
const selectedUserId = shallowRef<number | null>(null);
const loadedUserId = shallowRef<number | null>(null);
const userOptions = ref<UserView[]>([]);
interface MenuTreeInstance {
  getCheckedKeys: (leafOnly?: boolean) => Array<string | number>;
  setCheckedKeys: (keys: string[]) => void;
  filter: (value: string) => void;
}

const menuFilter = shallowRef('');
const menuTree = ref<MenuView[]>([]);
const menuTreeRef = shallowRef<MenuTreeInstance | null>(null);
const menuCheckedKeys = ref<string[]>([]);

const form = reactive({
  scopeType: 'TENANT',
  scopeColumn: '',
  scopeRule: '',
  enabled: true,
  status: 1
});

const effectiveTenantId = computed(() => (authStore.isSysAdmin ? authStore.activeTenantId : authStore.tenantId));

const selectedUser = computed(() => {
  if (!selectedUserId.value) {
    return null;
  }
  return userOptions.value.find((item) => item.id === selectedUserId.value) || null;
});

const showScopeColumn = computed(() => ['SELF', 'ORG', 'ORG_SUBTREE'].includes(form.scopeType));
const showScopeRule = computed(() => form.scopeType === 'CUSTOM');

/**
 * 校验是否为合法正整数用户 ID。
 */
const isValidPositiveUserId = (value: unknown): value is number => {
  return typeof value === 'number' && Number.isInteger(value) && value > 0;
};

/**
 * 格式化用户下拉选项展示。
 */
const formatUserLabel = (user: UserView): string => {
  const displayName = user.nickname?.trim() ? `${user.nickname.trim()} (${user.username})` : user.username;
  return `${displayName} · ID:${user.id}`;
};

/**
 * 加载可选用户列表（支持关键词检索与体验账号优先排序）。
 */
const loadUserOptions = async (keyword = '') => {
  usersLoading.value = true;
  try {
    const pageResult = await fetchUsers({
      tenantId: authStore.isSysAdmin ? effectiveTenantId.value || undefined : undefined,
      keyword: keyword.trim() || undefined,
      page: 1,
      size: 50
    });
    const list = pageResult?.list || [];
    userOptions.value = [...list].sort((a, b) => (b.isExperience || 0) - (a.isExperience || 0));
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载用户列表失败');
  } finally {
    usersLoading.value = false;
  }
};

/**
 * 收集菜单编码。
 *
 * @param menus 菜单列表
 * @return 编码列表
 * @author 余炘洋
 * @date 2026-01-27
 */
const collectMenuCodes = (menus: MenuView[]): string[] => {
  const result: string[] = [];
  const traverse = (list: MenuView[]) => {
    list.forEach((menu) => {
      if (menu.menuCode) {
        result.push(menu.menuCode);
      }
      if (menu.children && menu.children.length > 0) {
        traverse(menu.children);
      }
    });
  };
  traverse(menus);
  return Array.from(new Set(result));
};

/**
 * 获取已勾选菜单编码。
 *
 * @return 编码列表
 * @author 余炘洋
 * @date 2026-01-27
 */
const resolveCheckedMenus = (): string[] => {
  if (!menuTreeRef.value) {
    return menuCheckedKeys.value;
  }
  const leafKeys = menuTreeRef.value.getCheckedKeys(true);
  return Array.isArray(leafKeys) ? leafKeys.map((item) => String(item)) : [];
};

/**
 * 应用菜单白名单。
 *
 * @param codes 菜单编码
 * @author 余炘洋
 * @date 2026-01-27
 */
const applyMenuWhitelist = (codes: string[]) => {
  menuCheckedKeys.value = codes;
  nextTick(() => {
    if (menuTreeRef.value) {
      menuTreeRef.value.setCheckedKeys(codes || []);
    }
  });
};

/**
 * 重置表单至初始状态。
 */
const resetPolicyForm = () => {
  loadedUserId.value = null;
  applyMenuWhitelist([]);
  form.scopeType = 'TENANT';
  form.scopeColumn = '';
  form.scopeRule = '';
  form.enabled = true;
  form.status = 1;
};

/**
 * 加载菜单树。
 *
 * @author 余炘洋
 * @date 2026-01-27
 */
const loadMenus = async () => {
  menuLoading.value = true;
  try {
    menuTree.value = await fetchMenus();
    applyMenuWhitelist(menuCheckedKeys.value);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载菜单失败');
  } finally {
    menuLoading.value = false;
  }
};

/**
 * 菜单过滤函数。
 *
 * @param value 关键词
 * @param data 菜单节点
 * @return 是否命中
 * @author 余炘洋
 * @date 2026-01-27
 */
const filterMenuNode = (value: string, data: MenuView) => {
  if (!value) {
    return true;
  }
  const keyword = value.toLowerCase();
  const text = `${data.menuName || ''} ${data.menuCode || ''}`.toLowerCase();
  return text.includes(keyword);
};

/**
 * 全选菜单。
 *
 * @author 余炘洋
 * @date 2026-01-27
 */
const handleSelectAllMenus = () => {
  const codes = collectMenuCodes(menuTree.value);
  applyMenuWhitelist(codes);
};

/**
 * 清空菜单。
 *
 * @author 余炘洋
 * @date 2026-01-27
 */
const handleClearMenus = () => {
  applyMenuWhitelist([]);
};

/**
 * 加载体验账号策略。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const handleLoad = async () => {
  const userId = selectedUserId.value;
  if (!isValidPositiveUserId(userId)) {
    ElMessage.warning('请先选择有效的目标用户');
    return;
  }
  loading.value = true;
  try {
    const data = await fetchExperiencePolicy(userId);
    applyView(data);
    loadedUserId.value = userId;
    ElMessage.success('已加载体验账号策略');
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载失败');
  } finally {
    loading.value = false;
  }
};

/**
 * 切换选中用户时自动加载其体验账号策略。
 */
const handleUserSelectChange = (userId: number | null) => {
  if (!isValidPositiveUserId(userId)) {
    resetPolicyForm();
    return;
  }
  handleLoad();
};

/**
 * 保存体验账号策略。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const handleSave = async () => {
  const userId = selectedUserId.value;
  if (!isValidPositiveUserId(userId)) {
    ElMessage.warning('请先选择有效的目标用户');
    return;
  }
  if (loadedUserId.value !== userId) {
    ElMessage.warning('请先加载该用户的当前策略，再执行保存');
    return;
  }
  const payload: ExperiencePolicyRequest = {
    menuWhitelist: resolveCheckedMenus(),
    dataScopeOverride: {
      scopeType: form.scopeType || undefined,
      scopeColumn: showScopeColumn.value ? (form.scopeColumn.trim() || undefined) : undefined,
      scopeRule: showScopeRule.value ? (form.scopeRule.trim() || undefined) : undefined
    },
    enabled: form.enabled
  };
  saving.value = true;
  try {
    const data = await saveExperiencePolicy(userId, payload);
    applyView(data);
    loadedUserId.value = userId;
    ElMessage.success('策略已保存');
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存失败');
  } finally {
    saving.value = false;
  }
};

/**
 * 应用策略视图。
 *
 * @param view 视图数据
 * @author 余炘洋
 * @date 2026-01-26
 */
const applyView = (view: ExperiencePolicyView) => {
  applyMenuWhitelist(view.menuWhitelist || []);
  form.scopeType = view.dataScopeOverride?.scopeType || 'TENANT';
  form.scopeColumn = view.dataScopeOverride?.scopeColumn || '';
  form.scopeRule = view.dataScopeOverride?.scopeRule || '';
  form.status = view.status ?? 1;
  form.enabled = view.status == null ? true : view.status === 1;
};

watch(menuFilter, (value) => {
  if (menuTreeRef.value) {
    menuTreeRef.value.filter(value);
  }
});

watch(effectiveTenantId, (nextTenantId, previousTenantId) => {
  if (nextTenantId === previousTenantId) {
    return;
  }
  selectedUserId.value = null;
  resetPolicyForm();
  loadUserOptions();
});

const handleMenuCheck = () => {
  menuCheckedKeys.value = resolveCheckedMenus();
};

const menuCountLabel = computed(() => `${menuCheckedKeys.value.length} 项已选`);

onMounted(() => {
  loadMenus();
  loadUserOptions();
});
</script>

<template>
  <div class="page">
    <div class="header-block">
      <div class="page-title">体验账号</div>
      <div class="page-desc">选择目标账号后，配置其菜单白名单与数据权限覆盖策略。</div>
    </div>

    <el-card class="card" shadow="never">
      <div class="form-row">
        <el-select
          v-model="selectedUserId"
          class="user-select"
          filterable
          remote
          clearable
          reserve-keyword
          placeholder="搜索并选择目标用户（按昵称或用户名）"
          :remote-method="loadUserOptions"
          :loading="usersLoading"
          @change="handleUserSelectChange"
        >
          <el-option
            v-for="user in userOptions"
            :key="user.id"
            :label="formatUserLabel(user)"
            :value="user.id"
          >
            <div class="user-option-row">
              <span>{{ formatUserLabel(user) }}</span>
              <el-tag v-if="user.isExperience === 1" size="small" type="warning" effect="light">
                体验账号
              </el-tag>
            </div>
          </el-option>
        </el-select>
        <el-button type="primary" :loading="loading" :disabled="!selectedUserId" @click="handleLoad">
          重新加载策略
        </el-button>
      </div>

      <div v-if="selectedUser && loadedUserId === selectedUser.id" class="selected-user-banner">
        <span>当前配置账号：</span>
        <strong>{{ selectedUser.nickname || selectedUser.username }}</strong>
        <span class="banner-meta">用户名：{{ selectedUser.username }}</span>
        <span class="banner-meta">ID：{{ selectedUser.id }}</span>
        <el-tag v-if="selectedUser.isExperience === 1" size="small" type="warning" effect="light">体验账号</el-tag>
      </div>

      <el-form label-width="110px" class="form">
        <el-form-item label="菜单白名单">
          <div class="menu-panel">
            <div class="menu-toolbar">
              <el-input v-model="menuFilter" placeholder="搜索菜单名称/编码" style="max-width: 260px"/>
              <div class="menu-actions">
                <el-tag size="small" type="info">{{ menuCountLabel }}</el-tag>
                <el-button size="small" @click="handleSelectAllMenus">全选</el-button>
                <el-button size="small" @click="handleClearMenus">清空</el-button>
              </div>
            </div>
            <el-tree
              ref="menuTreeRef"
              v-loading="menuLoading"
              :data="menuTree"
              node-key="menuCode"
              show-checkbox
              default-expand-all
              :filter-node-method="filterMenuNode"
              :props="{children: 'children', label: 'menuName'}"
              class="menu-tree"
              @check="handleMenuCheck"
            >
              <template #default="{data}">
                <span class="menu-node">
                  <span class="menu-name">{{ data.menuName || '未命名菜单' }}</span>
                  <span v-if="data.menuCode" class="menu-code">{{ data.menuCode }}</span>
                </span>
              </template>
            </el-tree>
          </div>
        </el-form-item>
        <el-form-item label="数据范围">
          <el-select v-model="form.scopeType" style="width: 100%">
            <el-option label="租户（默认按租户隔离）" value="TENANT"/>
            <el-option label="全部（不附加行级过滤）" value="ALL"/>
            <el-option label="指定组织" value="ORG"/>
            <el-option label="组织及下级" value="ORG_SUBTREE"/>
            <el-option label="仅自己" value="SELF"/>
            <el-option label="自定义" value="CUSTOM"/>
          </el-select>
        </el-form-item>
        <el-form-item v-if="showScopeColumn" label="范围字段">
          <el-input
            v-model="form.scopeColumn"
            placeholder="请填写用于行级过滤的字段名，如 creator_id 或 org_code"
          />
        </el-form-item>
        <el-form-item v-if="showScopeRule" label="自定义规则">
          <el-input v-model="form.scopeRule" placeholder="请填写受控自定义过滤规则表达式"/>
        </el-form-item>
        <el-form-item label="是否启用">
          <el-switch v-model="form.enabled" active-text="启用" inactive-text="停用"/>
        </el-form-item>
      </el-form>

      <div class="actions">
        <el-button
          type="primary"
          :loading="saving"
          :disabled="!selectedUserId || loadedUserId !== selectedUserId"
          @click="handleSave"
        >
          保存策略
        </el-button>
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.page {
  padding: 6px;
}

.header-block {
  margin-bottom: 12px;
}

.page-title {
  font-size: 20px;
  font-weight: 600;
  margin-bottom: 6px;
}

.page-desc {
  color: #64748b;
  font-size: 13px;
}

.card {
  border-radius: 14px;
  border: 1px solid #e2e8f0;
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.05);
}

.form-row {
  display: flex;
  gap: 12px;
  align-items: center;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.user-select {
  width: 340px;
  max-width: 100%;
}

.user-option-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.selected-user-banner {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  margin-bottom: 14px;
  border-radius: 10px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  font-size: 13px;
  color: #334155;
}

.banner-meta {
  color: #64748b;
  font-size: 12px;
}

.form {
  margin-top: 12px;
}

.actions {
  display: flex;
  justify-content: flex-end;
}

.menu-panel {
  width: 100%;
}

.menu-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.menu-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.menu-tree {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 12px;
  max-height: 360px;
  overflow: auto;
  background: #f8fafc;
}

.menu-node {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.menu-code {
  font-size: 12px;
  color: #64748b;
}

@media (max-width: 640px) {
  .user-select {
    width: 100%;
  }
}
</style>
