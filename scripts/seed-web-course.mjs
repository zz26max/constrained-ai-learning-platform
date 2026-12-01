#!/usr/bin/env node
import { Session } from './demo-seed.mjs'
import { course, firstSubmission } from './web-course-content.mjs'

const title = 'Web 开发基础 · 实践一班'
const teacherName = 'web.class.teacher'
const studentName = 'web.class.student'
const password = process.env.WEB_COURSE_PASSWORD
const iso = days => new Date(Date.now() + days * 86400000).toISOString()
const api = '/api/v1'
const get = async (session, path) => (await session.request('GET', api + path)).data
const post = async (session, path, body) => (await session.request('POST', api + path, body)).data
const put = async (session, path, body) => (await session.request('PUT', api + path, body)).data

async function account(username, displayName, role, inviteCode) {
  const session = new Session()
  try {
    await session.login(username, password)
  } catch (error) {
    if (error.status !== 401) throw error
    const result = await session.register({username, password, displayName, mode:'school', role, ...(inviteCode ? {inviteCode} : {})})
    if (result.existing) throw new Error('注册失败或账号已存在，请检查口令及邀请码')
  }
  return session
}

async function main() {
  if (!password) throw new Error('请设置 WEB_COURSE_PASSWORD（符合平台注册密码规则）')
  const teacher = await account(teacherName, '林老师', 'teacher')
  const {currentTermId} = await get(teacher, '/me/config')
  const list = await get(teacher, '/teacher/offerings?page=1&pageSize=100&termId=' + currentTermId)
  const offering = list.items.find(x => x.title === title) ?? await post(teacher, '/teacher/offerings', {
    courseId:'00000000-0000-4000-8000-000000000110', title, groupName:'实践一班', termId:currentTermId, progressUnit:'chapter'
  })
  const root = '/teacher/offerings/' + offering.id
  let student = new Session()
  try {
    await student.login(studentName,password)
  } catch (error) {
    if (error.status !== 401) throw error
    const invite = await post(teacher,root+'/invites',{expiresAt:iso(7),maxUses:1})
    student = await account(studentName,'陈书宁','student',invite.inviteCode)
  }
  const courses = (await get(student,'/me/courses')).items
  if (!courses.some(x=>x.offeringId===offering.id)) throw new Error('体验学生不在目标班级，停止导入')
  const chapters = (await get(teacher, root + '/chapters')).items
  const points = (await get(teacher, root + '/knowledge-points')).items
  const assignments = (await get(teacher, root + '/assignments?page=1&pageSize=100')).items
  const created = []
  for (const [index, def] of course.entries()) {
    const chapter = chapters.find(x => x.title === def.title) ?? await post(teacher, root + '/chapters', {number:index+1,title:def.title,summary:def.point,isRequired:true})
    const point = points.find(x => x.title === def.point) ?? await post(teacher, root + '/knowledge-points', {chapterId:chapter.id,title:def.point,description:def.requirements.join('；'),order:index+1})
    const chapterPath = '/teacher/chapters/' + chapter.id
    const detail = await get(teacher, chapterPath)
    if (!detail.resources.some(x => x.title === '学习讲义：' + def.title)) {
      await post(teacher, chapterPath + '/resources', {title:'学习讲义：'+def.title,knowledgePointId:point.id,type:'markdown',content:def.lesson+'\n\n## 延伸阅读\n\n[MDN 中文学习区]('+def.source+')',url:null,order:1})
    }
    if (chapter.publicationState !== 'published') await post(teacher, chapterPath+'/publish', {})
    const rubric = [{criterionId:'task',title:'任务完成',description:def.requirements.join('；'),maxScore:60},{criterionId:'quality',title:'作品质量与自查',description:'结构清晰，检查结果与作品一致。',maxScore:40}]
    const assignment = assignments.find(x => x.title === def.task) ?? await post(teacher, root+'/assignments',{
      chapterId:chapter.id,title:def.task,type:'web_lab',isRequired:true,description:def.title,requirements:def.requirements,
      estimatedMinutes:45,knowledgePointIds:[point.id],dueAt:iso(index===0?14:7+index*7),lateUntil:null,allowResubmit:true,maxAttempts:3,maxScore:100,rubric,initialFiles:def.initial,aiPolicyVersion:null
    })
    if (assignment.publicationState !== 'published') {
      const path = '/teacher/assignments/'+assignment.id
      const policy = await get(teacher,path+'/check-policy')
      if (!policy.config) await put(teacher,path+'/check-policy',{baseVersion:policy.version,config:{kind:'web_lab',rules:def.rules}})
      await post(teacher,path+'/publish',{})
    }
    created.push({chapterId:chapter.id,pointId:point.id,id:assignment.id})
  }
  const first = created[0]
  const path = '/assignments/'+first.id
  const submissions = (await get(student,path+'/submissions?page=1&pageSize=10')).items
  let submission = submissions.at(-1)
  if (!submission) {
    const workspace = await get(student,path+'/workspace')
    if (workspace.revision > 0) throw new Error('已有未提交的工作区，保留原作品，停止预置提交')
    const saved = await put(student,path+'/workspace',{baseRevision:workspace.revision,files:firstSubmission,activeFile:'index.html'})
    await put(student,'/chapters/'+first.chapterId+'/progress',{status:'completed'})
    submission = await post(student,path+'/submissions',{workspaceRevision:saved.revision,reflection:'整理了活动名称、时间和书目，报名链接还需要再检查。'})
  }
  const feedbackPath = '/teacher/submissions/'+submission.id+'/feedback'
  const draft = await get(teacher,feedbackPath)
  if (!draft.feedback) {
    if (submissions.length) throw new Error('已存在未评价的提交，保留学生作品，请教师人工批阅')
    const saved = await post(teacher,feedbackPath,{
      baseVersion:draft.baseVersion ?? 0,score:88,
      rubricResults:[{criterionId:'task',score:54,comment:'时间、地点、书目清楚，报名链接的文字需要更具体。'},{criterionId:'quality',score:34,comment:'标题层级合理，建议单独阅读链接文字检查其目的。'}],
      comment:'活动信息完整。报名链接目前只写了“点这里”，请改为“阅读报名说明”，然后检查链接是否跳到报名区域。',
      knowledgeEvaluations:[{knowledgePointId:first.pointId,result:'needs_practice',note:'应使用脱离上下文也有意义的链接文字。'}]
    })
    await post(teacher,feedbackPath+'/publish',{baseVersion:saved.version})
  } else if (draft.feedback.status !== 'published') {
    throw new Error('已有未发布评价，保持原评价，请人工确认后发布')
  }
  console.log(JSON.stringify({offeringId:offering.id,teacher:teacherName,student:studentName,chapters:created,submissionId:submission.id,courseCount:courses.length},null,2))
}

main().catch(error=>{console.error(error.message);process.exitCode=1})
