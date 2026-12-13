/* Three-material equipment fusion in the classic UC visual shell. */
(function () {
  'use strict';
  const PAGE_SIZE = 6;
  const qualities = ['普通', '优秀', '杰出', '卓越', '传说', '黑色'];
  /* 经典界面：橙装 quality 4 可以继续融合成黑装（原版 composeType=3）；
   * 黑装 quality 5 可以继续洗练。现代界面已删除黑装内容，橙装仍是顶端，不能融合。 */
  const modernMode = () => !(UI.currentUiMode && UI.currentUiMode() === 'classic');
  const cannotMerge = (gear) => !!gear && (gear.quality > 5 || (modernMode() && gear.quality === 4));
  /* 融合费用按**材料品质**分档（State.gearCostOf）：白 30 / 绿 40 / 蓝 50 / 紫 60 / 橙 200。 */
  const costOf = (gear) => (gear ? State.gearCostOf(gear.quality) : 0);
  const esc = (value) => String(value == null ? '' : value).replace(/[&<>"']/g,
    (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  /* 装备图标与「我的装备」同一套 gearImg（橙装/黑装沿用同名紫装的现代贴图）。 */
  const art = (gear) => (UI.classic && typeof UI.classic.gearImg === 'function')
    ? UI.classic.gearImg(gear)
    : '<img alt="" src="images/ui/icons/gear/gear-' + Number(gear.id) +
      '.png" onerror="this.style.visibility=\'hidden\'">';
  /* 现代界面只融合有贴图的装备：无贴图的套（怒战/深海/机器猫/圣熊/凤凰）不进材料列表，
   * 产物也只在有贴图的里挑，否则合出来是空白卡。经典界面用经典画稿，不受限。 */
  const hasArt = (gear) => (!modernMode() || !UI.classic || typeof UI.classic.gearHasArt !== 'function')
    ? true : !!UI.classic.gearHasArt(gear);
  const targetAllowed = (id) => hasArt({ id: Number(id) });

  function open() {
    const classic = UI.classic;
    if (!classic) return;
    let selected = [], pageIndex = 0, busy = false;
    const page = classic.page('status', 'status', '', {
      cls: 'fusion-board',
      left: '<span class="footer-left">' + classic.btn('我的装备', 'gears', 'small gold') + '</span>'
    });
    const board = page.querySelector('.fusion-board');
    page.setAttribute('aria-label', '装备融合');

    const PART_NAME = ['头巾', '手套', '衣服', '鞋子'];
    const extTags = (gear, compact) => {
      const list = gear ? State.extText(gear.ext) : [];
      return '<div class="fusion-ext-line' + (compact ? ' compact' : '') + '">' +
        (list.length ? list.map((x) => '<span class="fusion-ext-tag">' + esc(x) + '</span>').join('')
          : '<span class="fusion-ext-none">无词条</span>') + '</div>';
    };
    function validation(gears) {
      if (selected.length !== 3) return '请选择 3 件同品质的未穿戴装备';
      if (new Set(selected).size !== 3) return '同一件装备只能放入一次';
      const materials = selected.map((key) => gears.find((gear) => gear.key === key));
      if (materials.some((gear) => !gear)) return '材料已发生变化，请重新选择';
      if (materials.some((gear) => gear.used)) return '已穿戴的装备不能作为融合材料';
      if (materials.some(cannotMerge)) return modernMode() ? '现代界面已删除黑装，橙装不能再融合' : '该装备不能作为融合材料';
      if (materials.some((gear) => gear.quality !== materials[0].quality)) return '需要 3 件同品质的装备';
      const cost = State.gearCostOf(materials[0].quality);
      if (State.state().goldPoint < cost) return '金松果不足，还需要 ' + (cost - State.state().goldPoint) + ' 个';
      return '';
    }

    function render(focus) {
      if (!page.isConnected) return;
      const gears = State.myGears().filter(hasArt);
      // Another game action may have removed or equipped a selected instance.
      selected = selected.filter((key) => gears.some((gear) => gear.key === key && !gear.used && !cannotMerge(gear)));
      const first = gears.find((gear) => gear.key === selected[0]);
      // The original dictionary installs its own window.Map implementation.
      const groups = Object.create(null);
      gears.forEach((gear) => {
        if (gear.used || cannotMerge(gear)) return;
        const key = String(gear.quality);
        groups[key] = (groups[key] || 0) + 1;
      });
      const groupKey = (gear) => String(gear.quality);
      const unusable = (gear) => gear.used || cannotMerge(gear);
      const inventory = gears.slice().sort((a, b) =>
        Number(unusable(a)) - Number(unusable(b)) ||
        (groups[groupKey(b)] || 0) - (groups[groupKey(a)] || 0) ||
        b.quality - a.quality ||
        State.gearPart(a.id) - State.gearPart(b.id) ||
        a.id - b.id || String(a.key).localeCompare(String(b.key)));
      const pages = Math.max(1, Math.ceil(inventory.length / PAGE_SIZE));
      pageIndex = Math.max(0, Math.min(pageIndex, pages - 1));
      const reason = validation(gears);
      const materials = [0, 1, 2].map((index) => {
        const gear = gears.find((item) => item.key === selected[index]);
        return (index ? '<span class="fusion-plus" aria-hidden="true">+</span>' : '') +
          '<button type="button" class="fusion-material ' + (gear ? 'filled q' + gear.quality : 'empty') +
          '" data-fusion-slot="' + index + '" aria-label="' + esc(gear ? '移除材料 ' + (index + 1) + '：' + gear.name : '材料 ' + (index + 1) + '，请在下方选择装备') + '"' + (gear ? '' : ' disabled') + '>' +
          '<span class="fusion-frame">' + (gear ? art(gear) + '<span class="fusion-remove" aria-hidden="true">×</span>' : '<span class="fusion-add" aria-hidden="true">+</span>') +
          '<span class="fusion-slot-number" aria-hidden="true">' + (index + 1) + '</span></span>' +
          '<span class="fusion-material-name">' + (gear ? esc(gear.name) : '放入装备') + '</span>' +
          (gear ? extTags(gear, true) : '') + '</button>';
      }).join('');
      const cards = inventory.slice(pageIndex * PAGE_SIZE, (pageIndex + 1) * PAGE_SIZE).map((gear) => {
        const chosen = selected.includes(gear.key);
        const unavailable = gear.used ? '已穿戴' : cannotMerge(gear) ? '最高品质'
          : first && gear.quality !== first.quality ? '需同品质'
          : selected.length === 3 && !chosen ? '材料已放满' : '';
        const sameGroup = groups[groupKey(gear)] || 0;
        const caption = chosen ? '材料 ' + (selected.indexOf(gear.key) + 1)
          : unavailable || (sameGroup >= 3 ? '同品质 ' + sameGroup + ' 件' : '可放入');
        const effects = State.extText(gear.ext).join('，');
        const detail = gear.name + '，' + qualities[gear.quality] + '，' + State.gearAttrText(gear, { name: true }) + (effects ? '，' + effects : '');
        return '<button type="button" class="fusion-gear q' + gear.quality + (chosen ? ' selected' : '') +
          '" data-fusion-gear="' + esc(gear.key) + '" aria-pressed="' + chosen + '" aria-label="' + esc(detail + '，' + (chosen ? '已放入，点击移除' : unavailable || '点击放入')) + '" title="' + esc(detail) + '"' + (unavailable && !chosen ? ' disabled' : '') + '>' +
          '<span class="fusion-frame">' + art(gear) +
          '<span class="fusion-quality-tag q' + gear.quality + '">' + qualities[gear.quality] + '</span>' +
          '<span class="fusion-card-state">' + esc(caption) + '</span></span>' +
          '<span class="fusion-gear-name">' + esc(gear.name) + '</span>' + extTags(gear) + '</button>';
      }).join('');
      const pips = [0, 1, 2].map((i) => '<i class="' + (i < selected.length ? 'on' : '') + '"></i>').join('');
      const nextQuality = first ? (first.quality >= 5 ? 5 : first.quality + 1) : 0;
      const previewLabel = first ? (first.quality >= 5 ? '黑装洗练' : (qualities[nextQuality] || '') + '装备') : '更高品质';
      /* 产物部位从三件材料随机（联机口径），页面不承诺「同套必得 / 首件部位」。 */
      const pickedGears = selected.map((key) => gears.find((g) => g.key === key)).filter(Boolean);
      const previewHint = first ? '产物部位从三件材料随机' : '必得 1 件';
      const guaranteeText = first && first.quality >= 5 ? '同品质黑装洗练 · 材料会被消耗' : '品质提升一级 · 材料会被消耗';
      const pickedTags = new Set();
      pickedGears.forEach((g) => State.extText(g.ext).forEach((x) => pickedTags.add(x)));
      const pickedHtml = selected.length
        ? '<div class="fusion-picked-exts"><b>可继承词条</b><div class="fusion-ext-tags">' +
            ([...pickedTags].map((x) => '<span class="fusion-ext-tag">' + esc(x) + '</span>').join('') ||
              '<span class="fusion-ext-none">所选材料没有词条</span>') + '</div></div>'
        : '';
      board.innerHTML = '<header class="fusion-heading"><h2>装备融合</h2>' +
        '<ol class="fusion-steps"><li class="on"><b>1</b>选择材料</li><li' + (selected.length === 3 ? ' class="on"' : '') + '><b>2</b>融合</li><li><b>3</b>获得装备</li></ol>' +
        '<span class="fusion-wallet">' + classic.goldIcon() + '<span>金松果 <b>' + State.state().goldPoint + '</b></span></span></header>' +
        '<div class="fusion-workbench"><div class="fusion-materials" aria-label="融合材料">' + materials + '</div>' +
        '<span class="fusion-arrow" aria-hidden="true">➜</span><div class="fusion-preview ' + (first ? 'q' + nextQuality : 'missing') + '"><span class="fusion-frame"><span class="fusion-question">?</span></span><span class="fusion-preview-label">' + previewLabel + '</span><span class="fusion-preview-hint">' + previewHint + '</span></div>' +
        '<div class="fusion-operation"><span class="fusion-cost">' + (first ? '消耗 <b>' + costOf(first) + '</b> 金松果' : '按品质 30 / 40 / 50 / 60') + '</span><button type="button" class="uc-button gold" data-fusion-action="fuse"' + (reason || busy ? ' disabled' : '') + '>开始融合</button><span class="fusion-guarantee">' + guaranteeText + '</span>' + pickedHtml + '</div></div>' +
        /* 规则条必须单行（flex + nowrap + 省略号）：整段说明塞这里会被 <br> 拆成竖条并挤掉装备列表。 */
        '<p class="fusion-rules"><b>规则</b>' +
        '<span class="fusion-rules-text">3 件<em>同品质</em>装备（部位/名字可不同）→ 品质高一级；产物部位从三件材料随机；词条按星级/材料顺序继承前两条。</span>' +
        '<button type="button" class="uc-button tiny muted" data-fusion-action="rules">详细规则</button></p>' +
        '<div class="fusion-inventory-panel"><div class="fusion-inventory-heading"><h3>选择装备<span class="fusion-pips" aria-label="已放入 ' + selected.length + ' / 3">' + pips + '</span><span class="fusion-count">已放入 ' + selected.length + '/3</span></h3><button type="button" class="uc-button tiny muted" data-fusion-action="clear"' + (selected.length ? '' : ' disabled') + '>清空材料</button><div class="fusion-pagination"><button type="button" class="uc-button tiny" data-fusion-action="previous" aria-label="上一页装备"' + (pageIndex === 0 ? ' disabled' : '') + '><i class="chev chev-l" aria-hidden="true"></i></button><span>' + (pageIndex + 1) + ' / ' + pages + '</span><button type="button" class="uc-button tiny" data-fusion-action="next" aria-label="下一页装备"' + (pageIndex + 1 >= pages ? ' disabled' : '') + '><i class="chev chev-r" aria-hidden="true"></i></button></div></div>' +
        '<div class="fusion-inventory">' + (cards || '<div class="fusion-empty">还没有可以选择的装备。<br><span>收集装备碎片，可在道具中合成装备。</span></div>') + '</div></div>' +
        '<p class="fusion-status' + (!reason ? ' ready' : '') + '" role="status" aria-live="polite"><i aria-hidden="true">' + (reason ? '!' : '✓') + '</i>' + esc(reason || '材料已齐全，可以融合！') + '</p>';

      board.querySelectorAll('[data-fusion-slot]').forEach((button) => {
        button.onclick = () => { selected.splice(Number(button.dataset.fusionSlot), 1); render({ action: 'clear' }); };
      });
      board.querySelectorAll('[data-fusion-gear]').forEach((button) => {
        button.onclick = () => {
          const key = button.dataset.fusionGear;
          const current = State.myGears(), gear = current.find((item) => item.key === key);
          if (!gear || gear.used || cannotMerge(gear)) return;
          if (selected.includes(key)) selected = selected.filter((item) => item !== key);
          else {
            const material = current.find((item) => item.key === selected[0]);
            /* 只要求同品质（部位/名字可不同）：经典融合页传 allowMixedParts:true，
             * 产物部位沿用第一件材料；再按部位拦会让部位不同的材料永远选不进去。 */
            if (selected.length >= 3 || material && material.quality !== gear.quality) return;
            selected.push(key);
          }
          render({ key });
        };
      });
      const action = (name) => board.querySelector('[data-fusion-action="' + name + '"]');
      action('clear').onclick = () => { selected = []; render({ action: 'clear' }); };
      action('previous').onclick = () => { pageIndex--; render({ action: 'previous' }); };
      action('next').onclick = () => { pageIndex++; render({ action: 'next' }); };
      action('fuse').onclick = fuse;
      action('rules').onclick = showRules;
      if (focus) {
        const target = focus.key ? [...board.querySelectorAll('[data-fusion-gear]')].find((button) => button.dataset.fusionGear === focus.key) : action(focus.action);
        if (target && !target.disabled) target.focus({ preventScroll: true });
        else { const next = board.querySelector('[data-fusion-gear]:not(:disabled)'); if (next) next.focus({ preventScroll: true }); }
      }
    }

    function showRules() {
      const pct = (v) => Math.round(v * 100) + '%';
      const mutant = pct(Number(State.FUSION_ONLINE_MUTANT_RATE) || 0.02);
      classic.modal('融合规则', '<div class="fusion-help">' +
        '<p><b>材料</b>3 件同品质、未穿戴的装备，会被消耗；部位和名字可以完全不同。</p>' +
        '<p><b>费用</b>白 ' + State.gearCostOf(0) + ' · 绿 ' + State.gearCostOf(1) +
        ' · 蓝 ' + State.gearCostOf(2) + ' · 紫 ' + State.gearCostOf(3) + ' · 橙 ' + State.gearCostOf(4) +
        ' · 黑 ' + State.gearCostOf(5) + ' 金松果（按材料品质）。</p>' +
        '<p><b>产物</b>部位从三件材料中随机取一件，品质高一级；3 紫 → 传说橙（可镶嵌宝石）；' +
        (modernMode() ? '现代界面已删除黑装，橙装不能再融合。' : '3 橙 → 黑色装备；3 件黑装可继续洗练。') + '</p>' +
        '<p><b>变异</b>产物优先落在来源材料同套；存在其它套时 ' + mutant + ' 概率变异到变异池：' +
        '紫档为狂战/深海/机器猫，橙档为怒战/深海/狂战/机器猫，黑档为深海/机器猫/怒战/狂战。没有同套目标时才从其它套随机。</p>' +
        '<p><b>词条</b>按星级从高到低继承前两条，同星级按材料和词条顺序排列；第三条从其余材料词条中随机。' +
        '同名词条按各自出现次数参与；每条继承后另有 ' + pct(State.FUSION_EXT_UPGRADE_RATE) +
        ' 概率升 1 星（上限 3 星）。低品质按已有词条槽位截断（蓝 1 / 紫 2 / 橙黑 3）。</p>' +
        '</div>', [{ label: '知道了', cls: 'gold' }]);
    }

    function fuse() {
      if (busy || !page.isConnected) return;
      const gears = State.myGears().filter(hasArt), reason = validation(gears);
      if (reason) { render(); classic.toast(reason); return; }
      const previousQuality = gears.find((gear) => gear.key === selected[0]).quality;
      const previousCost = State.gearCostOf(previousQuality);
      busy = true;
      let result;
      try { result = State.mergeGears(selected.slice(), { allowMixedParts: true, targetAllowed }); }
      finally { busy = false; }
      if (!result.ok) { render(); classic.toast(result.msg); return; }
      selected = []; pageIndex = 0; render();
      const gear = result.gear;
      const effects = State.extText(gear.ext);
      /* 卖出入口用 close:false：确认框叠在介绍页上，取消后介绍页仍在。 */
      const success = classic.modal('融合成功', '<div class="fusion-success"><div class="fusion-success-item q' + gear.quality + '"><span class="fusion-frame">' + art(gear) + '</span><strong>' + esc(gear.name) + '</strong></div><div class="fusion-success-details"><div class="fusion-quality-change"><span class="q' + previousQuality + '">' + qualities[previousQuality] + '</span><span aria-hidden="true"> → </span><strong class="q' + gear.quality + '">' + qualities[gear.quality] + '</strong></div><p>基本属性：' + esc(State.gearAttrText(gear, { name: true })) + '<br>使用等级：' + gear.useLevel + ' 级</p>' + (gear.mutant && Number(gear.quality) >= 3 ? '<p class="fusion-mutant">⚡ <b>' + (gear.quality === 5 ? '黑装变异' : '狂战变异') + '</b>：产物变异到了' + (gear.quality === 5 ? '深海/机器猫/怒战/狂战' : '狂战') + '套。</p>' : '') + (effects.length ? '<p class="fusion-effects">' + effects.map(esc).join('<br>') + '</p>' : '') + '</div></div><p class="fusion-success-note">已消耗 3 件材料和 ' + previousCost + ' 金松果，新装备（' + (PART_NAME[State.gearPart(gear.id)] || '装备') + '）已放入装备背包。</p>', [
        { label: '卖出', cls: 'muted', close: false, run: () => {
            const range = State.gearSellRange(State.gearQuality(gear));
            classic.modal('卖出装备', '<p>确定以 <b>' + range[0] + '~' + range[1] + '</b> 金松果卖出【' + esc(gear.name) + '】吗？</p>', [
              { label: '卖出', cls: 'gold', run: () => {
                  const got = State.sellGear(gear.key);
                  success.close();
                  if (got > 0) { classic.toast('卖出【' + gear.name + '】，获得 ' + got + ' 金松果'); render(); }
                  else { classic.toast('这件装备已不在背包里'); render(); }
                } },
              { label: '返回', cls: 'muted' }
            ], { small: true });
          } },
        { label: '继续融合', run: () => render({ action: 'clear' }) },
        { label: '查看装备', cls: 'gold', run: () => UI.runAction('gears') }
      ]);
    }
    render();
    return page;
  }
  window.ClassicFusion = Object.freeze({ open });
})();
