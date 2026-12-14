import { describe, expect, it } from 'vitest';
import type { WorkflowDefinition } from '../../api/workflow';
import {
  addStage,
  allSteps,
  branchKey,
  caseKey,
  catchKey,
  defaultKey,
  elseKey,
  findStep,
  flatten,
  insertStep,
  locate,
  loopKey,
  moveStep,
  newStep,
  parallelKey,
  problemTarget,
  removeStep,
  shiftStage,
  shiftStep,
  stageKey,
  stepIds,
  tryKey,
  uniqueId,
} from './model';

const def = (): WorkflowDefinition => ({
  trigger: { type: 'record_created', table: 'x_t' },
  stages: [
    {
      id: 'main',
      steps: [
        { id: 'find', type: 'action', action: 'lookup_record', inputs: { table: 'sys_user' } },
        {
          id: 'check',
          type: 'if',
          branches: [
            {
              conditions: [{ value: '{{steps.find.found}}', operator: '=', compare: 'true' }],
              steps: [{ id: 'set', type: 'action', action: 'update_record', inputs: { values: { a: '1' } } }],
            },
          ],
        },
        { id: 'stop', type: 'end', state: 'completed' },
      ],
    },
    { id: 'later', steps: [] },
  ],
});

describe('workflow 설계 모델', () => {
  it('스텝 위치를 찾고 if 가지 안까지 id를 모은다', () => {
    const d = def();
    expect(stepIds(d)).toEqual(['find', 'check', 'set', 'stop']);
    expect(locate(d, 'set')).toEqual({ key: branchKey('check', 0), index: 0 });
    expect(findStep(d, 'stop')?.type).toBe('end');
    // 찾기만 해서는 정의를 바꾸지 않는다 (else가 없는 if)
    expect(d.stages[0]?.steps[1]).not.toHaveProperty('else');
  });

  it('새 스텝은 겹치지 않는 id를 받는다', () => {
    const d = def();
    expect(uniqueId(['a', 'a_2'], 'a')).toBe('a_3');
    expect(newStep(d, 'update_record').id).toBe('update');
    expect(newStep(d, 'end').id).toBe('end');
    const withIf = insertStep(d, stageKey(1), newStep(d, 'if'));
    expect(newStep(withIf, 'if').id).toBe('check_3');
  });

  it('다른 목록·else로 옮기고, if를 자기 가지 안으로는 옮기지 않는다', () => {
    const d = def();
    const moved = moveStep(d, 'find', elseKey('check'), 0);
    expect(locate(moved, 'find')).toEqual({ key: elseKey('check'), index: 0 });
    expect(d.stages[0]?.steps.map((s) => s.id)).toEqual(['find', 'check', 'stop']); // 원본은 그대로
    expect(moveStep(d, 'check', branchKey('check', 0), 0)).toBe(d);
    const toStage = moveStep(d, 'set', stageKey(1), 0);
    expect(toStage.stages[1]?.steps.map((s) => s.id)).toEqual(['set']);
  });

  it('키보드로 위·아래, 단계 순서 바꾸기, 삭제', () => {
    const d = def();
    expect(shiftStep(d, 'find', 1).stages[0]?.steps.map((s) => s.id)).toEqual(['check', 'find', 'stop']);
    expect(shiftStep(d, 'find', -1)).toBe(d);
    expect(shiftStage(addStage(d), 2, -1).stages.map((s) => s.id)).toEqual(['main', 'stage', 'later']);
    expect(stepIds(removeStep(d, 'check'))).toEqual(['find', 'stop']);
  });

  it('검사 문제 경로를 카드로 바꾼다', () => {
    const d = def();
    expect(problemTarget(d, 'trigger.table')).toEqual({ kind: 'trigger' });
    expect(problemTarget(d, 'variables[0].name')).toEqual({ kind: 'trigger' });
    expect(problemTarget(d, 'stages[0].steps[0].inputs.table')).toEqual({ kind: 'step', id: 'find' });
    expect(problemTarget(d, 'stages[0].steps[1].branches[0].steps[0].inputs.values.a')).toEqual({ kind: 'step', id: 'set' });
    expect(problemTarget(d, 'stages[0].steps[1].branches[0].conditions[0].operator')).toEqual({ kind: 'step', id: 'check' });
    expect(problemTarget(d, 'stages[1].id')).toEqual({ kind: 'stage', index: 1 });
    expect(problemTarget(d, '')).toEqual({ kind: 'definition' });
  });

  it('차이 표시용으로 정의를 경로별로 편다', () => {
    expect(flatten({ trigger: { type: 'api' }, stages: [{ id: 's', steps: [] }] })).toEqual({
      'trigger.type': 'api',
      'stages[0].id': 's',
      'stages[0].steps': [],
    });
  });
  it('사람 스텝을 만들고 모든 스텝을 펼친다', () => {
    const d = def();
    const task = newStep(d, 'user_task');
    expect(task).toMatchObject({ id: 'task', type: 'user_task', outcomes: [{ id: 'done' }] });
    expect(newStep(d, 'go_to_stage')).toEqual({ id: 'back', type: 'go_to_stage', stage: 'main' });
    expect(allSteps(d).map((s) => s.id)).toEqual(['find', 'check', 'set', 'stop']);
  });

  it('try 스텝의 본문·catch에 스텝을 넣고 옮기며, 검사 경로를 가리킨다', () => {
    let d = def();
    const guard = newStep(d, 'try');
    expect(guard).toEqual({ id: 'try', type: 'try', steps: [], catch: [] });
    d = insertStep(d, stageKey(0), guard);
    const call = newStep(d, 'rest');
    expect(call).toMatchObject({ id: 'rest', action: 'rest', inputs: { api: '', function: '' } });
    d = insertStep(d, tryKey('try'), call);
    d = insertStep(d, catchKey('try'), newStep(d, 'log'));
    expect(stepIds(d)).toEqual(['find', 'check', 'set', 'stop', 'try', 'rest', 'log']);
    expect(locate(d, 'log')).toEqual({ key: catchKey('try'), index: 0 });
    // 자기 안으로는 옮기지 않는다
    expect(moveStep(d, 'try', tryKey('try'), 0)).toBe(d);
    d = moveStep(d, 'find', tryKey('try'), 0);
    expect(locate(d, 'find')).toEqual({ key: tryKey('try'), index: 0 });
    expect(problemTarget(d, 'stages[0].steps[2].catch[0].inputs.message')).toEqual({ kind: 'step', id: 'log' });
    expect(problemTarget(d, 'stages[0].steps[2].steps[1].inputs.api')).toEqual({ kind: 'step', id: 'rest' });
    expect(newStep(d, 'send_notification').id).toBe('notify');
    expect(newStep(d, 'assign')).toMatchObject({ inputs: { assignee: { type: 'group' } } });
  });

  it('switch case·default와 반복 본문에 스텝을 넣고, 검사 경로를 가리킨다', () => {
    let d = def();
    const sw = newStep(d, 'switch');
    expect(sw).toEqual({ id: 'switch', type: 'switch', value: '', cases: [{ equals: '', steps: [] }], default: [] });
    d = insertStep(d, stageKey(0), sw);
    d = insertStep(d, caseKey('switch', 0), newStep(d, 'wait'));
    d = insertStep(d, defaultKey('switch'), newStep(d, 'for_each'));
    d = insertStep(d, loopKey('each'), newStep(d, 'until'));
    d = insertStep(d, loopKey('repeat'), newStep(d, 'log'));
    expect(stepIds(d).slice(4)).toEqual(['switch', 'wait', 'each', 'repeat', 'log']);
    expect(locate(d, 'log')).toEqual({ key: loopKey('repeat'), index: 0 });
    // 반복을 자기 본문 안으로는 옮기지 않는다
    expect(moveStep(d, 'each', loopKey('repeat'), 0)).toBe(d);
    expect(problemTarget(d, 'stages[0].steps[3].cases[0].steps[0].seconds')).toEqual({ kind: 'step', id: 'wait' });
    expect(problemTarget(d, 'stages[0].steps[3].default[0].steps[0].steps[0].inputs.message')).toEqual({ kind: 'step', id: 'log' });
    expect(problemTarget(d, 'stages[0].steps[3].default[0].items')).toEqual({ kind: 'step', id: 'each' });
  });

  it('parallel 갈래에 스텝을 넣고, 검사 경로를 가리킨다', () => {
    let d = def();
    const par = newStep(d, 'parallel');
    expect(par).toEqual({ id: 'parallel', type: 'parallel', mode: 'all', branches: [{ steps: [] }, { steps: [] }] });
    d = insertStep(d, stageKey(0), par);
    d = insertStep(d, parallelKey('parallel', 0), newStep(d, 'log'));
    d = insertStep(d, parallelKey('parallel', 1), newStep(d, 'subflow'));
    expect(locate(d, 'subflow')).toEqual({ key: parallelKey('parallel', 1), index: 0 });
    expect(findStep(d, 'subflow')).toEqual({ id: 'subflow', type: 'subflow', workflow: '', inputs: {} });
    // parallel을 자기 갈래 안으로는 옮기지 않는다
    expect(moveStep(d, 'parallel', parallelKey('parallel', 0), 0)).toBe(d);
    expect(problemTarget(d, 'stages[0].steps[3].branches[1].steps[0].workflow')).toEqual({ kind: 'step', id: 'subflow' });
    expect(problemTarget(d, 'stages[0].steps[3].branches[0].steps[0]')).toEqual({ kind: 'step', id: 'log' });
  });
});
