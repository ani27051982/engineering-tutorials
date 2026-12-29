/**
 * Unit tests for todos.service.
 *
 * @author Animesh Kumar Dubey
 */
import { BadRequestException, NotFoundException } from '@nestjs/common';
import { Repository } from 'typeorm';
import { TodoEntity } from '../../src/todos/todo.entity';
import { TodosService } from '../../src/todos/todos.service';

/** TodosService against a mocked repository: checks the rules, not SQL. */
describe('TodosService (unit)', () => {
  const rows: TodoEntity[] = [
    { id: 1, owner: 'a@example.com', title: 'Write tests', done: false },
    { id: 2, owner: 'a@example.com', title: 'Ship', done: true },
  ];
  let repo: Record<string, jest.Mock>;
  let service: TodosService;

  beforeEach(() => {
    const stored = rows.map((r) => ({ ...r }));
    repo = {
      find: jest.fn(async () => stored),
      findOneBy: jest.fn(async ({ id, owner }) => stored.find((r) => r.id === id && r.owner === owner) ?? null),
      create: jest.fn((partial) => ({ ...partial })),
      save: jest.fn(async (entity) => ({ id: 3, ...entity })),
      update: jest.fn(async ({ id, owner }, columns) => {
        const row = stored.find((r) => r.id === id && r.owner === owner);
        if (row) Object.assign(row, columns);
        return { affected: row ? 1 : 0, raw: [] };
      }),
      delete: jest.fn(async ({ owner }) => ({ affected: owner === 'a@example.com' ? 1 : 0, raw: [] })),
    };
    service = new TodosService(repo as unknown as Repository<TodoEntity>);
  });

  it('lists with the shared filter and counters, hiding the owner column', async () => {
    const all = await service.list('a@example.com');
    expect(all).toEqual({
      todos: [
        { id: 1, title: 'Write tests', done: false },
        { id: 2, title: 'Ship', done: true },
      ],
      remaining: 1,
      label: '1 item left',
    });
    expect((await service.list('a@example.com', 'completed')).todos.map((t) => t.id)).toEqual([2]);
  });

  it('rejects an unknown filter with the shared message', async () => {
    await expect(service.list('a@example.com', 'urgent')).rejects.toThrow(new BadRequestException('Unknown filter urgent'));
  });

  it('trims and validates the title on create', async () => {
    await expect(service.create('a@example.com', '  Buy milk ')).resolves.toEqual({ id: 3, title: 'Buy milk', done: false });
    await expect(service.create('a@example.com', '   ')).rejects.toThrow('Title is required');
    await expect(service.create('a@example.com', undefined)).rejects.toThrow('Title is required');
    await expect(service.create('a@example.com', 'x'.repeat(101))).rejects.toThrow('Title must be 100 characters or fewer');
  });

  it('answers 404 for a todo that belongs to someone else', async () => {
    await expect(service.update('b@example.com', 1, { done: true })).rejects.toBeInstanceOf(NotFoundException);
    await expect(service.remove('b@example.com', 1)).rejects.toThrow('No todo with id 1');
  });

  it('renames and ticks in one update', async () => {
    const updated = await service.update('a@example.com', 1, { title: ' Write more tests ', done: true });
    expect(updated).toEqual({ id: 1, title: 'Write more tests', done: true });
    expect(repo.update).toHaveBeenCalledWith({ id: 1, owner: 'a@example.com' }, { title: 'Write more tests', done: true });
  });

  it('sends no UPDATE for an empty change, and none for an id no column can hold', async () => {
    await expect(service.update('a@example.com', 1, {})).resolves.toEqual({ id: 1, title: 'Write tests', done: false });
    await expect(service.update('a@example.com', 2_147_483_648, { done: true })).rejects.toBeInstanceOf(NotFoundException);
    await expect(service.remove('a@example.com', 2_147_483_648)).rejects.toBeInstanceOf(NotFoundException);
    expect(repo.update).not.toHaveBeenCalled();
    expect(repo.delete).not.toHaveBeenCalled();
  });

  it('reports how many completed todos were cleared', async () => {
    await expect(service.clearCompleted('a@example.com')).resolves.toEqual({ removed: 1 });
    expect(repo.delete).toHaveBeenCalledWith({ owner: 'a@example.com', done: true });
  });
});
