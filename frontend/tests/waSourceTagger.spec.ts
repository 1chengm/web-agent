import { describe, expect, it } from 'vitest';
import {
  tagVueTemplateSource,
  waSourceTaggerPlugin,
} from '../../builder-image/template/vite-plugin-wa-source-tagger';

describe('vite-plugin-wa-source-tagger (Builder Dual-Layer Vue SFC AST Tagger)', () => {
  it('injects data-wa-loc on native HTML elements and data-wa-owner on custom Vue components', () => {
    const sfc = `<template>
  <section class="hero">
    <h1 v-if="showTitle">欢迎使用 Epsilon</h1>
    <PricingCard :plan="pro" @select="onSelect" />
    <img src="/banner.png"/>
    <button @click="go">立即开始</button>
  </section>
</template>
<script setup lang="ts">
const showTitle = true;
</script>`;

    const result = tagVueTemplateSource(sfc, 'src/views/HomeView.vue');

    expect(result).toContain('<section data-wa-loc="src/views/HomeView.vue:2:3" class="hero">');
    expect(result).toContain('<h1 data-wa-loc="src/views/HomeView.vue:3:5" v-if="showTitle">');
    expect(result).toContain(
      '<PricingCard data-wa-owner="src/views/HomeView.vue:4:5" :plan="pro" @select="onSelect" />',
    );
    expect(result).toContain('<img data-wa-loc="src/views/HomeView.vue:5:5" src="/banner.png"/>');
    expect(result).toContain('<button data-wa-loc="src/views/HomeView.vue:6:5" @click="go">');
    // Custom component MUST NOT receive data-wa-loc
    expect(result).not.toMatch(/<PricingCard[^>]*data-wa-loc=/);
  });

  it('skips Vue virtual/built-in tags (template, slot, component, transition, keep-alive, teleport, suspense)', () => {
    const sfc = `<template>
  <div>
    <template v-if="ok">
      <slot name="header" />
      <component :is="activeComp" />
      <transition name="fade">
        <span>Inside transition</span>
      </transition>
      <TransitionGroup name="list">
        <p>Item</p>
      </TransitionGroup>
      <keep-alive>
        <MyWidget />
      </keep-alive>
      <teleport to="body">
        <aside>Modal</aside>
      </teleport>
      <suspense>
        <main>Async</main>
      </suspense>
    </template>
  </div>
</template>`;

    const result = tagVueTemplateSource(sfc, 'src/components/Wrapper.vue');

    expect(result).not.toMatch(/<template[^>]*data-wa-/);
    expect(result).not.toMatch(/<slot[^>]*data-wa-/);
    expect(result).not.toMatch(/<component[^>]*data-wa-/);
    expect(result).not.toMatch(/<transition[^>]*data-wa-/i);
    expect(result).not.toMatch(/<keep-alive[^>]*data-wa-/i);
    expect(result).not.toMatch(/<teleport[^>]*data-wa-/i);
    expect(result).not.toMatch(/<suspense[^>]*data-wa-/i);

    expect(result).toContain('<span data-wa-loc="src/components/Wrapper.vue:7:9">');
    expect(result).toContain('<MyWidget data-wa-owner="src/components/Wrapper.vue:13:9" />');
    expect(result).toContain('<aside data-wa-loc="src/components/Wrapper.vue:16:9">');
  });

  it('does not duplicate existing data-wa-loc or data-wa-owner attributes', () => {
    const sfc = `<template>
  <div data-wa-loc="custom:1:1">
    <CustomCard data-wa-owner="custom:2:2" />
  </div>
</template>`;

    const result = tagVueTemplateSource(sfc, 'src/App.vue');
    expect(result).toBe(sfc);
  });

  it('plugin transform only processes src/**/*.vue and ignores node_modules or non-src files', () => {
    const plugin = waSourceTaggerPlugin();
    const configResolved = plugin.configResolved as (cfg: { root: string }) => void;
    configResolved({ root: '/workspace' });

    const transform = plugin.transform as (
      code: string,
      id: string,
    ) => { code: string; map: null } | null;

    const sample = '<template><div>Hello</div></template>';

    expect(transform(sample, '/workspace/node_modules/pkg/Foo.vue')).toBeNull();
    expect(transform(sample, '/workspace/other/Bar.vue')).toBeNull();
    expect(transform(sample, '/workspace/src/main.ts')).toBeNull();

    const transformed = transform(sample, '/workspace/src/App.vue');
    expect(transformed?.code).toContain('<div data-wa-loc="src/App.vue:1:11">');
  });

  it('injects dormant cross-origin postMessage inspector bridge via transformIndexHtml', () => {
    const plugin = waSourceTaggerPlugin();
    const transformIndexHtml = plugin.transformIndexHtml as () => Array<{
      tag: string;
      attrs?: Record<string, string>;
      children?: string;
      injectTo?: string;
    }>;

    const descriptors = transformIndexHtml();
    expect(descriptors).toHaveLength(1);
    expect(descriptors[0].tag).toBe('script');
    expect(descriptors[0].attrs?.['data-wa-inspector-bridge']).toBe('true');
    expect(descriptors[0].children).toContain('wa-preview-inspector');
    expect(descriptors[0].children).toContain('window.parent.postMessage');
  });
});
