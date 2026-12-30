// 此脚本仅由分类页加载。无脚本时所有专题和正文保留静态链接，搜索和滚动按钮保持隐藏。
(() => {
  const rail = document.querySelector(".category-rail");
  const menu = rail.querySelector(".category-switch");
  const active = menu.querySelector('[aria-current="page"]');
  const [previous, next] = rail.querySelectorAll("button");

  // 左右按钮仅用于横排目录。末端允许一像素舍入差，避免缩放后出现不能继续滚动的按钮。
  function updateButtons() {
    previous.disabled = menu.scrollLeft < 1;
    next.disabled = menu.scrollWidth - menu.clientWidth - menu.scrollLeft < 1;
  }

  // 隐藏按钮后再测量，防止缩放后按钮本身占用的宽度令短目录一直处于溢出状态。
  function positionMenu() {
    previous.hidden = next.hidden = true;
    if (menu.scrollWidth > menu.clientWidth + 1) {
      // 按钮占据两侧空间，先显示再测量。直接定位到当前项，避免首次打开末尾专题时闪过目录开头。
      previous.hidden = next.hidden = false;
      // 仅移动专题栏，不能用 scrollIntoView 把阅读位置从正文锚点拉回封面。用户主动翻页仍可平滑滚动。
      menu.scrollTo({ left: active.offsetLeft - (menu.clientWidth - active.offsetWidth) / 2, behavior: "instant" });
      updateButtons();
    } else if (menu.scrollHeight > menu.clientHeight + 1) {
      // 桌面侧栏内容超过视口时，在目录内部定位到当前专题。
      menu.scrollTop = active.offsetTop - (menu.clientHeight - active.offsetHeight) / 2;
    }
  }
  // 触屏可直接横滑，按钮为鼠标和键盘用户提供等价入口，翻动后保留一部分相邻标签。
  for (const [button, direction] of [[previous, -1], [next, 1]]) {
    // 每次读当前可见宽度，旋转手机后仍按新尺寸移动。
    button.addEventListener("click", () => menu.scrollBy({ left: direction * menu.clientWidth * .72 }));
  }
  // 原生滚动、调整窗口以及首次加载都需同步边界与选中项。
  menu.addEventListener("scroll", updateButtons, { passive: true });
  window.addEventListener("resize", positionMenu);
  positionMenu();

  // 真正没有内容的分类只提供目录，不启用空查询框。
  const input = document.querySelector("[data-category-search]");
  if (!input) return;
  const empty = document.querySelector("[data-category-empty]");
  // 与归档一致，兼容全角英文、数字和大小写，用户输入不作为正则表达式执行。
  const normalize = value => value.normalize("NFKC").toLowerCase();
  // 初始化时缓存各区的搜索文本与标题计数。面试总页使用原分组锚点关联顶部索引。
  const sections = [];
  for (const section of document.querySelectorAll(".category-content > section")) {
    const index = section.id && document.querySelector('.topic-links a[href="#' + section.id + '"]');
    const count = index ? index.querySelector("span") : section.querySelector(".category-count");
    const rows = [];
    // 只匹配构建时写入的标题、摘要与标签，避免重复匹配日期和布局文案。
    for (const row of section.querySelectorAll("[data-search]")) {
      rows.push({ row, text: normalize(row.dataset.search) });
    }
    sections.push({ section, index, count, rows });
  }

  // 输入时原位过滤，空分区与指向它的索引一并隐藏，不改动原有专题或文章地址。
  function filterCategory() {
    const query = normalize(input.value.trim());
    let shown = 0;
    for (const { section, rows, index, count } of sections) {
      let matches = 0;
      // 空字符串匹配全部，用同一路径恢复搜索前的列表及数量。
      for (const { row, text } of rows) {
        row.hidden = !text.includes(query);
        // 匹配数仅统计本组显示的正文，关联面试不参与普通文章的篇数。
        if (!row.hidden) matches++;
      }
      // 普通分区的计数在标题旁，面试总页的计数在目录内，保留原有单位。
      section.hidden = matches === 0;
      if (index) index.hidden = section.hidden;
      count.textContent = index ? matches + " 篇" : String(matches);
      shown += matches;
    }
    // 仅在所有分区都无结果时显示一条状态提示。
    empty.hidden = shown !== 0;
  }
  // 搜索仅影响本页，Escape 清空并收起手机端输入框，使分类标题重新可见。
  input.addEventListener("input", filterCategory);
  input.addEventListener("keydown", event => {
    // 保留浏览器对普通文字、Tab 和组合键的默认处理。
    if (event.key !== "Escape") return;
    input.value = "";
    filterCategory();
    input.blur();
  });
  // 浏览器后退可能恢复表单内容。控件可用后仅在存在关键词时恢复筛选。
  input.parentElement.hidden = false;
  if (input.value) filterCategory();
})();
