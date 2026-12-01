// Original teaching material; MDN links are supplementary reading.
const base = 'https://developer.mozilla.org/zh-CN/docs/Learn_web_development'
const first = base + '/Getting_started/Your_first_website/'
const html = (body) => `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>校园读书会</title><link rel="stylesheet" href="style.css"></head>
<body>${body}<script src="script.js"></script></body></html>`
const body = '<main><h1>校园读书会</h1><p>周六 14:00 · 图书馆二楼</p><h2>本期书目</h2><ul><li>小王子</li><li>中国历代政治得失</li></ul><a href="#signup">阅读报名说明</a><section id="signup"><h2>报名方式</h2><p>活动现场登记。</p></section></main>'
const style = 'body { margin: 0; font: 16px/1.6 system-ui, sans-serif; color: #243348; } main { max-width: 680px; margin: auto; padding: 24px; box-sizing: border-box; } a { color: #2453a6; }'
const schedule = '<button id="toggle" aria-controls="schedule" aria-expanded="false">查看活动日程</button><section id="schedule" hidden><h2>活动日程</h2><p>14:00 自由交流，14:30 读书分享。</p></section>'
const interactive = body.replace('</main>', schedule + '</main>')
const js = "const button = document.querySelector('#toggle');\nconst schedule = document.querySelector('#schedule');\nbutton.addEventListener('click', () => { schedule.hidden = !schedule.hidden; button.setAttribute('aria-expanded', String(!schedule.hidden)); button.textContent = schedule.hidden ? '查看活动日程' : '收起活动日程'; });"
const files = (markup, css = '', script = '') => [{path:'index.html',content:html(markup)},{path:'style.css',content:css},{path:'script.js',content:script}]
const exists = (id, selector, title) => ({id, selector, title, check:'exists', expected:null, property:null, width:390})
const text = (id, selector, expected, title) => ({id, selector, title, check:'text', expected, property:null, width:390})
export const course = [
  {
    title:'把活动通知写成网页', point:'HTML 文档与语义',
    source:first+'Creating_the_content',
    lesson:'## 从信息到结构\n\n读书会需要让来访者第一眼看到活动名称、时间、地点与报名方式。先列出内容，再选择标签。h1 表示页面主题，h2 划分子主题，ul 和 li 表示并列书目，a 将读者引向具体位置。\n\n例如：\n\n`<a href="#signup">阅读报名说明</a>`\n\n链接目标需要与页面里的 id 对应。先建立标题和时间段，再添加书目与报名说明。最后只读标题，检查信息层级，并确认链接文字脱离上下文仍能理解。',
    task:'制作读书会活动通知', requirements:['用 h1 写出校园读书会','用列表列出至少两本书','写明活动时间、地点及报名方式','报名链接指向页面内说明'],
    initial:files('<main><!-- 在这里组织读书会活动信息 --></main>'), solution:files(body), rules:[text('heading','h1','校园读书会','活动标题'),exists('list','ul li','书目列表'),exists('signup','a[href="#signup"]','报名链接')]
  },
  {
    title:'让活动页在手机上也好读', point:'CSS 盒模型与响应式排版',
    source:first+'Styling_the_content',
    lesson:'## 可读性来自布局\n\n活动页要在手机和桌面上都能顺畅阅读。正文容器采用 max-width 限制行长，margin: auto 居中，padding 保持文字与屏幕边缘的距离。box-sizing: border-box 让内边距包含在盒子宽度内。\n\n示例：\n\n`main { max-width: 680px; margin: auto; padding: 24px; box-sizing: border-box; }`\n\n调整正文行高与链接色。把窗口缩到 390px，将一本书替换为较长的书名，观察文字是否自然换行、页面是否横向滚动。',
    task:'优化活动页的移动端排版', requirements:['限制正文宽度','为正文保留内边距','设置可读行高','在 390px 宽度检查无横向滚动'],
    initial:files(body), solution:files(body,style), rules:[exists('main','main','正文容器'),{id:'box',title:'盒模型',selector:'main',check:'css',expected:'border-box',property:'box-sizing',width:390},{id:'padding',title:'正文内边距',selector:'main',check:'css',expected:'24px',property:'padding-left',width:390}]
  },
  {
    title:'展开和收起活动日程', point:'DOM 事件与交互状态',
    source:first+'Adding_interactivity',
    lesson:'## 从按钮到状态\n\n给日程区域一个唯一 id。按钮使用 button，借助 aria-controls 指明控制的区域。通过 querySelector 找到按钮和日程，再用 addEventListener 监听 click。\n\n每次操作切换区域的 hidden 属性，同时同步 aria-expanded 和按钮文字。用 Tab 聚焦按钮，按 Enter，确认日程打开，再操作一次关闭。静态检查只确认按钮和日程存在，实际交互需要预览自查。',
    task:'为活动日程添加展开交互', requirements:['使用原生按钮','通过 aria-controls 关联日程','点击和键盘均可展开收起','同步按钮文字和 aria-expanded'],
    initial:files(interactive,style), solution:files(interactive,style,js), rules:[exists('button','button[aria-controls="schedule"]','日程按钮'),exists('schedule','#schedule','日程区域')]
  },
  {
    title:'根据反馈交付修订版', point:'自查与迭代',
    source:base+'/Core',
    lesson:'## 修订是一项完整的工作\n\n先阅读上一份评价，记录一个可复现的问题。例如报名链接只有“点这里”，脱离上下文后不知道目的。再找出对应 HTML 元素，修改成具体的动作文字。\n\n按四项检查作品：结构是否清晰、窄屏是否可阅读、键盘能否切换日程、链接是否指向正确位置。提交时写一段说明，依次描述问题、改动和验证结果。教师据此检查实际作品。',
    task:'提交读书会活动页修订版', requirements:['修订报名链接文字','保留可读排版和键盘交互','提交说明包含问题、改动与验证结果'],
    initial:files(interactive.replace('阅读报名说明','点这里'),style,js), solution:files(interactive,style,js), rules:[text('link','a[href="#signup"]','阅读报名说明','明确的报名链接'),exists('button','button[aria-controls="schedule"]','日程按钮')]
  }
]
export const firstSubmission = files(body.replace('阅读报名说明','点这里'))
