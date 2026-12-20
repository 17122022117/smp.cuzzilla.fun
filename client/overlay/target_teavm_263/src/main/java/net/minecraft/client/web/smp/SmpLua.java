// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A small Lua 5.2 interpreter: TaCZ ships each gun's animation logic (what plays when, what interrupts what) as a Lua
 * script, and we run those scripts as they are (docs/GUNS-PLAN.md § Actions). Plain Java, no Minecraft classes, so the
 * same code runs in a normal JVM test against the Lua library TaCZ itself uses (client/test/gunlab).
 *
 * The language is complete except goto, coroutines and the string/io/os libraries (no script uses them: a missing
 * function is a clear error, and the lab runs every script). Values: null = nil, Boolean, Double, String, Table, Fn, Host.
 */
final class SmpLua {
	/** An object of ours in a script: `context:name(args)`. */
	interface Host {
		Object call(String method, Object[] args);
	}

	interface Fn {
		Object[] call(Object[] args);
	}

	static final class LuaError extends RuntimeException {
		LuaError(final String message) {
			super(message);
		}
	}

	static class Table {
		private final Map<Object, Object> map = new HashMap<>();
		Table meta;

		Object raw(final Object key) {
			return map.get(key);
		}

		void rawSet(final Object key, final Object value) {
			if (value == null) {
				map.remove(key);
			} else {
				map.put(key, value);
			}
		}

		Object get(final Object key) {
			Object v = map.get(key);
			if (v != null || meta == null) {
				return v;
			}
			Object index = meta.raw("__index");
			if (index instanceof Table t) {
				return t.get(key);
			}
			return index instanceof Fn f ? first(f.call(new Object[] {this, key})) : null;
		}

		void set(final Object key, final Object value) {
			if (key == null || key instanceof Double d && d.isNaN()) {
				throw new LuaError("table index is nil or NaN");
			}
			if (meta != null && map.get(key) == null) {
				Object ni = meta.raw("__newindex");
				if (ni instanceof Table t) {
					t.set(key, value);
					return;
				}
				if (ni instanceof Fn f) {
					f.call(new Object[] {this, key, value});
					return;
				}
			}
			rawSet(key, value);
		}

		int length() {
			int n = 0;
			while (map.get((double) (n + 1)) != null) {
				n++;
			}
			return n;
		}

		List<Object> keys() {
			return new ArrayList<>(map.keySet());
		}
	}

	private static final Object[] NONE = new Object[0];

	static Object first(final Object[] r) {
		return r == null || r.length == 0 ? null : r[0];
	}

	/** Java numbers become Lua's. */
	static Object toLua(final Object v) {
		return v instanceof Number n && !(v instanceof Double) ? (Object) n.doubleValue() : v;
	}

	// ------------------------------------------------------------------ lexer

	private enum T { NAME, NUMBER, STRING, OP, KEYWORD, EOF }

	private static final java.util.Set<String> KEYWORDS = java.util.Set.of("and", "break", "do", "else", "elseif", "end",
		"false", "for", "function", "goto", "if", "in", "local", "nil", "not", "or", "repeat", "return", "then", "true",
		"until", "while");
	private static final String[] OPS = {"...", "..", "==", "~=", "<=", ">=", "::", "+", "-", "*", "/", "%", "^", "#", "<",
		">", "=", "(", ")", "{", "}", "[", "]", ";", ":", ",", "."};

	private record Token(T type, String text, double number, int line) {
	}

	private static List<Token> lex(final String chunk, final String s) {
		List<Token> out = new ArrayList<>();
		int i = 0, line = 1, n = s.length();
		if (n > 0 && s.charAt(0) == '\uFEFF') {
			i = 1;
		}
		outer:
		while (i < n) {
			char c = s.charAt(i);
			if (c == '\n') {
				line++;
				i++;
				continue;
			}
			if (c <= ' ') {
				i++;
				continue;
			}
			if (s.startsWith("--", i)) {
				int level = longLevel(s, i + 2);
				if (level >= 0) {
					String close = "]" + "=".repeat(level) + "]";
					int e = s.indexOf(close, i + 2);
					if (e < 0) {
						throw new LuaError(chunk + ":" + line + ": unfinished comment");
					}
					line += lines(s, i, e);
					i = e + close.length();
				} else {
					while (i < n && s.charAt(i) != '\n') {
						i++;
					}
				}
				continue;
			}
			if (Character.isLetter(c) || c == '_') {
				int j = i;
				while (j < n && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) {
					j++;
				}
				String w = s.substring(i, j);
				out.add(new Token(KEYWORDS.contains(w) ? T.KEYWORD : T.NAME, w, 0, line));
				i = j;
				continue;
			}
			if (c >= '0' && c <= '9' || c == '.' && i + 1 < n && s.charAt(i + 1) >= '0' && s.charAt(i + 1) <= '9') {
				int j = i;
				double v;
				if (c == '0' && i + 1 < n && (s.charAt(i + 1) | 32) == 'x') {
					j += 2;
					while (j < n && Character.digit(s.charAt(j), 16) >= 0) {
						j++;
					}
					v = Long.parseLong(s.substring(i + 2, j), 16);
				} else {
					while (j < n) {
						char d = s.charAt(j);
						boolean sign = (d == '+' || d == '-') && (s.charAt(j - 1) | 32) == 'e';
						if (!(d >= '0' && d <= '9' || d == '.' || (d | 32) == 'e' || sign)) {
							break;
						}
						j++;
					}
					v = Double.parseDouble(s.substring(i, j));
				}
				out.add(new Token(T.NUMBER, s.substring(i, j), v, line));
				i = j;
				continue;
			}
			if (c == '"' || c == '\'') {
				StringBuilder b = new StringBuilder();
				int j = i + 1;
				for (;; j++) {
					if (j >= n || s.charAt(j) == '\n') {
						throw new LuaError(chunk + ":" + line + ": unfinished string");
					}
					char d = s.charAt(j);
					if (d == c) {
						break;
					}
					if (d != '\\') {
						b.append(d);
						continue;
					}
					char e = s.charAt(++j);
					switch (e) {
						case 'n' -> b.append('\n');
						case 't' -> b.append('\t');
						case 'r' -> b.append('\r');
						case 'a' -> b.append((char) 7);
						case 'b' -> b.append('\b');
						case 'f' -> b.append('\f');
						case 'v' -> b.append((char) 11);
						default -> {
							if (e >= '0' && e <= '9') {
								int v = 0, k = 0;
								while (k < 3 && j < n && s.charAt(j) >= '0' && s.charAt(j) <= '9') {
									v = v * 10 + s.charAt(j) - '0';
									j++;
									k++;
								}
								j--;
								b.append((char) v);
							} else {
								b.append(e);      // \\ \" \' and an escaped line end
							}
						}
					}
				}
				out.add(new Token(T.STRING, b.toString(), 0, line));
				i = j + 1;
				continue;
			}
			int level = longLevel(s, i);
			if (level >= 0) {
				String close = "]" + "=".repeat(level) + "]";
				int from = i + level + 2, e = s.indexOf(close, from);
				if (e < 0) {
					throw new LuaError(chunk + ":" + line + ": unfinished long string");
				}
				String body = s.substring(from, e).replace("\r\n", "\n");
				out.add(new Token(T.STRING, body.startsWith("\n") ? body.substring(1) : body, 0, line));
				line += lines(s, i, e);
				i = e + close.length();
				continue;
			}
			for (String op : OPS) {
				if (s.startsWith(op, i)) {
					out.add(new Token(T.OP, op, 0, line));
					i += op.length();
					continue outer;
				}
			}
			throw new LuaError(chunk + ":" + line + ": unexpected '" + c + "'");
		}
		out.add(new Token(T.EOF, "<end>", 0, line));
		return out;
	}

	private static int longLevel(final String s, final int i) {
		if (i >= s.length() || s.charAt(i) != '[') {
			return -1;
		}
		int j = i + 1;
		while (j < s.length() && s.charAt(j) == '=') {
			j++;
		}
		return j < s.length() && s.charAt(j) == '[' ? j - i - 1 : -1;
	}

	private static int lines(final String s, final int from, final int to) {
		int n = 0;
		for (int i = from; i < to; i++) {
			if (s.charAt(i) == '\n') {
				n++;
			}
		}
		return n;
	}

	// ------------------------------------------------------------------ what a parsed program is made of

	private static final class Cell {
		Object v;

		Cell(final Object v) {
			this.v = v;
		}
	}

	/** One call of one function: its locals (a cell each, so closures keep them), what it captured, its varargs. */
	private static final class Frame {
		final Cell[] locals, up;
		final Object[] varargs;

		Frame(final int size, final Cell[] up, final Object[] varargs) {
			this.locals = new Cell[size];
			this.up = up;
			this.varargs = varargs;
		}
	}

	private abstract static class Expr {
		int line;

		abstract Object eval(Frame f);

		Object[] multi(final Frame f) {
			return new Object[] {eval(f)};
		}

		boolean isMulti() {
			return false;
		}
	}

	private abstract static class MultiExpr extends Expr {
		@Override
		Object eval(final Frame f) {
			return first(multi(f));
		}

		@Override
		boolean isMulti() {
			return true;
		}
	}

	private interface Assignable {
		void assign(Frame f, Object v);
	}

	/** null = went on; BREAK = leave the loop; anything else = return these values. */
	private interface Stat {
		Object[] run(Frame f);
	}

	private static final Object[] BREAK = new Object[1];

	private static Object[] evalAll(final Expr[] list, final Frame f) {
		int n = list.length;
		if (n == 0) {
			return NONE;
		}
		if (!list[n - 1].isMulti()) {
			Object[] out = new Object[n];
			for (int i = 0; i < n; i++) {
				out[i] = list[i].eval(f);
			}
			return out;
		}
		Object[] head = new Object[n - 1];
		for (int i = 0; i < n - 1; i++) {
			head[i] = list[i].eval(f);
		}
		Object[] tail = list[n - 1].multi(f);
		Object[] out = Arrays.copyOf(head, n - 1 + tail.length);
		System.arraycopy(tail, 0, out, n - 1, tail.length);
		return out;
	}

	private static Object[] block(final Stat[] body, final Frame f) {
		for (Stat s : body) {
			Object[] r = s.run(f);
			if (r != null) {
				return r;
			}
		}
		return null;
	}

	// ------------------------------------------------------------------ parser

	/** One function being parsed: where its locals live and what it captures from the one around it. */
	private static final class Scope {
		final Scope outer;
		final List<String> names = new ArrayList<>();    // active locals, innermost last
		final List<Integer> slots = new ArrayList<>();
		int size;
		final List<String> upNames = new ArrayList<>();
		final List<int[]> upFrom = new ArrayList<>();    // {1, local slot of the outer} or {0, captured index of the outer}
		boolean varargs;

		Scope(final Scope outer) {
			this.outer = outer;
		}

		int declare(final String name) {
			names.add(name);
			slots.add(size);
			return size++;
		}

		int local(final String name) {
			int i = names.lastIndexOf(name);
			return i < 0 ? -1 : slots.get(i);
		}

		int captured(final String name) {
			int i = upNames.indexOf(name);
			if (i >= 0) {
				return i;
			}
			if (outer == null) {
				return -1;
			}
			int slot = outer.local(name);
			int[] from = {1, slot};
			if (slot < 0) {
				int up = outer.captured(name);
				if (up < 0) {
					return -1;
				}
				from = new int[] {0, up};
			}
			upNames.add(name);
			upFrom.add(from);
			return upNames.size() - 1;
		}
	}

	private final class Parser {
		final String chunk;
		final List<Token> tokens;
		int at;
		Scope scope = new Scope(null);

		Parser(final String chunk, final String source) {
			this.chunk = chunk;
			this.tokens = lex(chunk, source);
			scope.varargs = true;
		}

		Token peek() {
			return tokens.get(at);
		}

		LuaError error(final String what) {
			return new LuaError(chunk + ":" + peek().line + ": " + what + " near '" + peek().text + "'");
		}

		boolean is(final String text) {
			Token t = peek();
			return (t.type == T.OP || t.type == T.KEYWORD) && t.text.equals(text);
		}

		boolean accept(final String text) {
			if (is(text)) {
				at++;
				return true;
			}
			return false;
		}

		void expect(final String text) {
			if (!accept(text)) {
				throw error("'" + text + "' expected");
			}
		}

		String name() {
			if (peek().type != T.NAME) {
				throw error("name expected");
			}
			return tokens.get(at++).text;
		}

		Stat[] blockUntil(final String... ends) {
			int keep = scope.names.size();
			List<Stat> out = new ArrayList<>();
			while (peek().type != T.EOF && !anyOf(ends)) {
				if (is("return")) {
					out.add(returnStat());
					if (peek().type != T.EOF && !anyOf(ends)) {
						throw error("end of block expected");
					}
					break;
				}
				Stat s = statement();
				if (s != null) {
					out.add(s);
				}
			}
			close(keep);
			return out.toArray(new Stat[0]);
		}

		void close(final int keep) {
			while (scope.names.size() > keep) {
				scope.names.remove(scope.names.size() - 1);
				scope.slots.remove(scope.slots.size() - 1);
			}
		}

		boolean anyOf(final String... ends) {
			for (String e : ends) {
				if (is(e)) {
					return true;
				}
			}
			return false;
		}

		Stat returnStat() {
			expect("return");
			Expr[] values = anyOf("end", "else", "elseif", "until", ";") || peek().type == T.EOF ? new Expr[0] : exprList();
			accept(";");
			return f -> evalAll(values, f);
		}

		Stat statement() {
			int line = peek().line;
			if (accept(";")) {
				return null;
			}
			if (accept("break")) {
				return f -> BREAK;
			}
			if (accept("do")) {
				Stat[] body = blockUntil("end");
				expect("end");
				return f -> block(body, f);
			}
			if (accept("while")) {
				Expr cond = expr();
				expect("do");
				Stat[] body = blockUntil("end");
				expect("end");
				return f -> {
					while (truthy(cond.eval(f))) {
						Object[] r = block(body, f);
						if (r == BREAK) {
							break;
						}
						if (r != null) {
							return r;
						}
					}
					return null;
				};
			}
			if (accept("repeat")) {
				int keep = scope.names.size();      // the condition still sees the body's locals
				List<Stat> list = new ArrayList<>();
				while (!is("until")) {
					if (is("return")) {
						list.add(returnStat());
						break;
					}
					Stat s = statement();
					if (s != null) {
						list.add(s);
					}
				}
				expect("until");
				Expr cond = expr();
				close(keep);
				Stat[] body = list.toArray(new Stat[0]);
				return f -> {
					do {
						Object[] r = block(body, f);
						if (r == BREAK) {
							break;
						}
						if (r != null) {
							return r;
						}
					} while (!truthy(cond.eval(f)));
					return null;
				};
			}
			if (accept("if")) {
				List<Expr> conds = new ArrayList<>();
				List<Stat[]> bodies = new ArrayList<>();
				Stat[] other = null;
				do {
					conds.add(expr());
					expect("then");
					bodies.add(blockUntil("elseif", "else", "end"));
				} while (accept("elseif"));
				if (accept("else")) {
					other = blockUntil("end");
				}
				expect("end");
				Expr[] c = conds.toArray(new Expr[0]);
				Stat[][] b = bodies.toArray(new Stat[0][]);
				Stat[] last = other;
				return f -> {
					for (int i = 0; i < c.length; i++) {
						if (truthy(c[i].eval(f))) {
							return block(b[i], f);
						}
					}
					return last == null ? null : block(last, f);
				};
			}
			if (accept("for")) {
				return forStat();
			}
			if (accept("function")) {
				String n = name();
				Expr target = variable(n);
				boolean method = false;
				while (is(".") || is(":")) {
					method = peek().text.equals(":");
					at++;
					target = index(target, constant(name()));
					if (method) {
						break;
					}
				}
				Expr fn = function(method);
				Assignable to = (Assignable) target;
				return f -> {
					to.assign(f, fn.eval(f));
					return null;
				};
			}
			if (accept("local")) {
				if (accept("function")) {
					int slot = scope.declare(name());      // visible inside itself
					Expr fn = function(false);
					return f -> {
						f.locals[slot] = new Cell(null);
						f.locals[slot].v = fn.eval(f);
						return null;
					};
				}
				List<String> names = new ArrayList<>();
				do {
					names.add(name());
				} while (accept(","));
				Expr[] values = accept("=") ? exprList() : new Expr[0];
				int[] slots = new int[names.size()];
				for (int i = 0; i < slots.length; i++) {
					slots[i] = scope.declare(names.get(i));
				}
				return f -> {
					Object[] v = evalAll(values, f);
					for (int i = 0; i < slots.length; i++) {
						f.locals[slots[i]] = new Cell(i < v.length ? v[i] : null);
					}
					return null;
				};
			}
			if (is("goto") || is("::")) {
				throw error("goto is not supported");
			}
			Expr e = suffixed();
			if (is("=") || is(",")) {
				List<Assignable> targets = new ArrayList<>();
				targets.add(target(e));
				while (accept(",")) {
					targets.add(target(suffixed()));
				}
				expect("=");
				Expr[] values = exprList();
				if (targets.size() == 1 && values.length == 1) {
					Assignable to = targets.get(0);
					return f -> {
						to.assign(f, values[0].eval(f));
						return null;
					};
				}
				return f -> {
					Object[] v = evalAll(values, f);
					for (int i = 0; i < targets.size(); i++) {
						targets.get(i).assign(f, i < v.length ? v[i] : null);
					}
					return null;
				};
			}
			if (!(e instanceof Call)) {
				throw new LuaError(chunk + ":" + line + ": a statement must be a call or an assignment");
			}
			return f -> {
				e.multi(f);
				return null;
			};
		}

		Assignable target(final Expr e) {
			if (e instanceof Assignable a) {
				return a;
			}
			throw error("cannot assign to this");
		}

		Stat forStat() {
			String first = name();
			int keep = scope.names.size();
			if (accept("=")) {
				Expr from = expr();
				expect(",");
				Expr to = expr();
				Expr step = accept(",") ? expr() : null;
				expect("do");
				int slot = scope.declare(first);
				Stat[] body = blockUntil("end");
				expect("end");
				close(keep);
				return f -> {
					double i = number(from.eval(f)), end = number(to.eval(f)), by = step == null ? 1 : number(step.eval(f));
					for (; by > 0 ? i <= end : i >= end; i += by) {
						f.locals[slot] = new Cell(i);
						Object[] r = block(body, f);
						if (r == BREAK) {
							break;
						}
						if (r != null) {
							return r;
						}
					}
					return null;
				};
			}
			List<String> names = new ArrayList<>(List.of(first));
			while (accept(",")) {
				names.add(name());
			}
			expect("in");
			Expr[] init = exprList();
			expect("do");
			int[] slots = new int[names.size()];
			for (int i = 0; i < slots.length; i++) {
				slots[i] = scope.declare(names.get(i));
			}
			Stat[] body = blockUntil("end");
			expect("end");
			close(keep);
			return f -> {
				Object[] g = Arrays.copyOf(evalAll(init, f), 3);
				Object control = g[2];
				while (true) {
					Object[] v = invoke(g[0], new Object[] {g[1], control}, "for iterator");
					control = first(v);
					if (control == null) {
						return null;
					}
					for (int i = 0; i < slots.length; i++) {
						f.locals[slots[i]] = new Cell(i < v.length ? v[i] : null);
					}
					Object[] r = block(body, f);
					if (r == BREAK) {
						return null;
					}
					if (r != null) {
						return r;
					}
				}
			};
		}

		Expr[] exprList() {
			List<Expr> out = new ArrayList<>();
			do {
				out.add(expr());
			} while (accept(","));
			return out.toArray(new Expr[0]);
		}

		Expr expr() {
			return binary(0);
		}

		/** Lua's precedences: {left, right}; right < left = right-associative. */
		int[] precedence() {
			Token t = peek();
			if (t.type != T.OP && t.type != T.KEYWORD) {
				return null;
			}
			return switch (t.text) {
				case "or" -> new int[] {1, 1};
				case "and" -> new int[] {2, 2};
				case "<", ">", "<=", ">=", "~=", "==" -> new int[] {3, 3};
				case ".." -> new int[] {5, 4};
				case "+", "-" -> new int[] {6, 6};
				case "*", "/", "%" -> new int[] {7, 7};
				case "^" -> new int[] {10, 9};
				default -> null;
			};
		}

		Expr binary(final int limit) {
			Expr left;
			int line = peek().line;
			if (is("not") || is("-") || is("#")) {
				String op = tokens.get(at++).text;
				Expr e = binary(8);
				left = new Expr() {
					@Override
					Object eval(final Frame f) {
						Object v = e.eval(f);
						return switch (op) {
							case "not" -> !truthy(v);
							case "-" -> -num(v, line);
							default -> {
								if (v instanceof String s) {
									yield (double) s.length();
								}
								if (v instanceof Table t) {
									yield (double) t.length();
								}
								throw at(line, "attempt to get length of a " + type(v));
							}
						};
					}
				};
			} else {
				left = simple();
			}
			int[] p;
			while ((p = precedence()) != null && p[0] > limit) {
				String op = tokens.get(at++).text;
				Expr a = left, b = binary(p[1]);
				left = new Expr() {
					@Override
					Object eval(final Frame f) {
						Object x = a.eval(f);
						if (op.equals("and")) {
							return truthy(x) ? b.eval(f) : x;
						}
						if (op.equals("or")) {
							return truthy(x) ? x : b.eval(f);
						}
						Object y = b.eval(f);
						return switch (op) {
							case "==" -> same(x, y);
							case "~=" -> !same(x, y);
							case "<" -> less(x, y, line);
							case ">" -> less(y, x, line);
							case "<=" -> lessEqual(x, y, line);
							case ">=" -> lessEqual(y, x, line);
							case ".." -> concat(x, line) + concat(y, line);
							case "+" -> num(x, line) + num(y, line);
							case "-" -> num(x, line) - num(y, line);
							case "*" -> num(x, line) * num(y, line);
							case "/" -> num(x, line) / num(y, line);
							case "^" -> Math.pow(num(x, line), num(y, line));
							default -> {
								double m = num(x, line), d = num(y, line);
								yield m - Math.floor(m / d) * d;
							}
						};
					}
				};
			}
			return left;
		}

		LuaError at(final int line, final String what) {
			return new LuaError(chunk + ":" + line + ": " + what);
		}

		double num(final Object v, final int line) {
			if (v instanceof Double d) {
				return d;
			}
			Object n = v instanceof String ? tonumber(v) : null;
			if (n == null) {
				throw at(line, "attempt to perform arithmetic on a " + type(v));
			}
			return (Double) n;
		}

		String concat(final Object v, final int line) {
			if (v instanceof String || v instanceof Double) {
				return str(v);
			}
			throw at(line, "attempt to concatenate a " + type(v));
		}

		boolean less(final Object x, final Object y, final int line) {
			if (x instanceof Double a && y instanceof Double b) {
				return a < b;
			}
			if (x instanceof String a && y instanceof String b) {
				return a.compareTo(b) < 0;
			}
			throw at(line, "attempt to compare " + type(x) + " with " + type(y));
		}

		boolean lessEqual(final Object x, final Object y, final int line) {
			if (x instanceof Double a && y instanceof Double b) {
				return a <= b;                           // (not !(b < a): NaN)
			}
			if (x instanceof String a && y instanceof String b) {
				return a.compareTo(b) <= 0;
			}
			throw at(line, "attempt to compare " + type(x) + " with " + type(y));
		}

		Expr constant(final Object v) {
			return new Expr() {
				@Override
				Object eval(final Frame f) {
					return v;
				}
			};
		}

		Expr simple() {
			Token t = peek();
			switch (t.type) {
				case NUMBER -> {
					at++;
					return constant(t.number);
				}
				case STRING -> {
					at++;
					return constant(t.text);
				}
				case KEYWORD -> {
					if (accept("nil")) {
						return constant(null);
					}
					if (accept("true")) {
						return constant(true);
					}
					if (accept("false")) {
						return constant(false);
					}
					if (accept("function")) {
						return function(false);
					}
				}
				case OP -> {
					if (is("{")) {
						return tableExpr();
					}
					if (accept("...")) {
						if (!scope.varargs) {
							throw error("cannot use '...' here");
						}
						return new MultiExpr() {
							@Override
							Object[] multi(final Frame f) {
								return f.varargs;
							}
						};
					}
				}
				default -> {
				}
			}
			return suffixed();
		}

		Expr variable(final String name) {
			int slot = scope.local(name);
			if (slot >= 0) {
				return new LocalVar(slot);
			}
			int up = scope.captured(name);
			return up >= 0 ? new UpVar(up) : new GlobalVar(name);
		}

		Expr index(final Expr object, final Expr key) {
			return new Index(object, key, chunk, peek().line);
		}

		Expr suffixed() {
			Expr e;
			if (accept("(")) {
				Expr inner = expr();
				expect(")");
				e = new Expr() {                            // parentheses cut a list to one value
					@Override
					Object eval(final Frame f) {
						return inner.eval(f);
					}
				};
			} else {
				e = variable(name());
			}
			while (true) {
				int line = peek().line;
				if (accept(".")) {
					e = index(e, constant(name()));
				} else if (accept("[")) {
					Expr key = expr();
					expect("]");
					e = index(e, key);
				} else if (accept(":")) {
					String method = name();
					e = new Call(e, method, args(), chunk, line);
				} else if (is("(") || is("{") || peek().type == T.STRING) {
					e = new Call(e, null, args(), chunk, line);
				} else {
					return e;
				}
			}
		}

		Expr[] args() {
			if (peek().type == T.STRING) {
				return new Expr[] {constant(tokens.get(at++).text)};
			}
			if (is("{")) {
				return new Expr[] {tableExpr()};
			}
			expect("(");
			if (accept(")")) {
				return new Expr[0];
			}
			Expr[] a = exprList();
			expect(")");
			return a;
		}

		Expr tableExpr() {
			expect("{");
			List<Expr> keys = new ArrayList<>(), values = new ArrayList<>(), items = new ArrayList<>();
			while (!is("}")) {
				if (accept("[")) {
					keys.add(expr());
					expect("]");
					expect("=");
					values.add(expr());
				} else if (peek().type == T.NAME && tokens.get(at + 1).type == T.OP && tokens.get(at + 1).text.equals("=")) {
					keys.add(constant(name()));
					expect("=");
					values.add(expr());
				} else {
					items.add(expr());
				}
				if (!accept(",") && !accept(";")) {
					break;
				}
			}
			expect("}");
			Expr[] list = items.toArray(new Expr[0]);
			return new Expr() {
				@Override
				Object eval(final Frame f) {
					Table t = new Table();
					for (int i = 0; i < keys.size(); i++) {
						t.set(keys.get(i).eval(f), values.get(i).eval(f));
					}
					Object[] v = evalAll(list, f);
					for (int i = 0; i < v.length; i++) {
						t.rawSet((double) (i + 1), v[i]);
					}
					return t;
				}
			};
		}

		Expr function(final boolean method) {
			Scope mine = new Scope(scope);
			scope = mine;
			if (method) {
				mine.declare("self");
			}
			expect("(");
			while (!is(")")) {
				if (accept("...")) {
					mine.varargs = true;
					break;
				}
				mine.declare(name());
				if (!accept(",")) {
					break;
				}
			}
			expect(")");
			int params = mine.size;
			Stat[] body = blockUntil("end");
			expect("end");
			scope = mine.outer;
			return new Closure(mine, params, body);
		}
	}

	private static final class Closure extends Expr {
		private final Scope scope;
		private final int params;
		private final Stat[] body;

		Closure(final Scope scope, final int params, final Stat[] body) {
			this.scope = scope;
			this.params = params;
			this.body = body;
		}

		@Override
		Object eval(final Frame f) {
			Cell[] up = new Cell[scope.upFrom.size()];
			for (int i = 0; i < up.length; i++) {
				int[] from = scope.upFrom.get(i);
				up[i] = from[0] == 1 ? f.locals[from[1]] : f.up[from[1]];
			}
			return fn(up);
		}

		Fn fn(final Cell[] up) {
			return args -> {
				Frame mine = new Frame(scope.size, up,
					scope.varargs && args.length > params ? Arrays.copyOfRange(args, params, args.length) : NONE);
				for (int i = 0; i < params; i++) {
					mine.locals[i] = new Cell(i < args.length ? args[i] : null);
				}
				Object[] r = block(body, mine);
				return r == null || r == BREAK ? NONE : r;
			};
		}
	}

	private static final class LocalVar extends Expr implements Assignable {
		private final int slot;

		LocalVar(final int slot) {
			this.slot = slot;
		}

		@Override
		Object eval(final Frame f) {
			return f.locals[slot].v;
		}

		@Override
		public void assign(final Frame f, final Object v) {
			f.locals[slot].v = v;
		}
	}

	private static final class UpVar extends Expr implements Assignable {
		private final int index;

		UpVar(final int index) {
			this.index = index;
		}

		@Override
		Object eval(final Frame f) {
			return f.up[index].v;
		}

		@Override
		public void assign(final Frame f, final Object v) {
			f.up[index].v = v;
		}
	}

	private final class GlobalVar extends Expr implements Assignable {
		private final String name;

		GlobalVar(final String name) {
			this.name = name;
		}

		@Override
		Object eval(final Frame f) {
			return globals.get(name);
		}

		@Override
		public void assign(final Frame f, final Object v) {
			globals.set(name, v);
		}
	}

	private static final class Index extends Expr implements Assignable {
		private final Expr object, key;
		private final String chunk;

		Index(final Expr object, final Expr key, final String chunk, final int line) {
			this.object = object;
			this.key = key;
			this.chunk = chunk;
			this.line = line;
		}

		@Override
		Object eval(final Frame f) {
			Object o = object.eval(f);
			if (o instanceof Table t) {
				return t.get(key.eval(f));
			}
			throw new LuaError(chunk + ":" + line + ": attempt to index a " + type(o) + " (key '" + str(key.eval(f)) + "')");
		}

		@Override
		public void assign(final Frame f, final Object v) {
			Object o = object.eval(f);
			if (!(o instanceof Table t)) {
				throw new LuaError(chunk + ":" + line + ": attempt to index a " + type(o) + " (key '" + str(key.eval(f)) + "')");
			}
			t.set(key.eval(f), v);
		}
	}

	private static final class Call extends MultiExpr {
		private final Expr target;
		private final String method;
		private final Expr[] args;
		private final String chunk;

		Call(final Expr target, final String method, final Expr[] args, final String chunk, final int line) {
			this.target = target;
			this.method = method;
			this.args = args;
			this.chunk = chunk;
			this.line = line;
		}

		@Override
		Object[] multi(final Frame f) {
			Object o = target.eval(f);
			if (method == null) {
				return invoke(o, evalAll(args, f), chunk + ":" + line);
			}
			Object[] a = evalAll(args, f);
			if (o instanceof Host h) {
				return new Object[] {toLua(h.call(method, a))};
			}
			if (!(o instanceof Table t)) {
				throw new LuaError(chunk + ":" + line + ": attempt to call method '" + method + "' of a " + type(o));
			}
			Object[] with = new Object[a.length + 1];
			with[0] = o;
			System.arraycopy(a, 0, with, 1, a.length);
			return invoke(t.get(method), with, chunk + ":" + line + " (" + method + ")");
		}
	}

	// ------------------------------------------------------------------ values

	static boolean truthy(final Object v) {
		return v != null && !Boolean.FALSE.equals(v);
	}

	private static boolean same(final Object x, final Object y) {
		if (x instanceof Double a && y instanceof Double b) {
			return a.doubleValue() == b.doubleValue();   // -0 == 0, NaN ~= NaN
		}
		return x == y || x != null && !(x instanceof Table) && x.equals(y);
	}

	static double number(final Object v) {
		if (v instanceof Double d) {
			return d;
		}
		Object n = tonumber(v);
		if (n == null) {
			throw new LuaError("number expected, got " + type(v));
		}
		return (Double) n;
	}

	private static Object tonumber(final Object v) {
		if (v instanceof Double) {
			return v;
		}
		if (v instanceof String s) {
			try {
				return Double.parseDouble(s.trim());
			} catch (NumberFormatException e) {
				return null;
			}
		}
		return null;
	}

	static String type(final Object v) {
		return v == null ? "nil" : v instanceof Boolean ? "boolean" : v instanceof Double ? "number" : v instanceof String ? "string"
			: v instanceof Table ? "table" : v instanceof Fn ? "function" : "userdata";
	}

	static String str(final Object v) {
		if (v == null) {
			return "nil";
		}
		if (v instanceof Double d) {
			return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString(d.longValue()) : Double.toString(d);
		}
		return v instanceof String || v instanceof Boolean ? v.toString() : type(v);
	}

	static Object[] invoke(final Object fn, final Object[] args, final String where) {
		if (fn instanceof Fn f) {
			return f.call(args);
		}
		if (fn instanceof Table t && t.meta != null && t.meta.raw("__call") instanceof Fn f) {
			Object[] with = new Object[args.length + 1];
			with[0] = t;
			System.arraycopy(args, 0, with, 1, args.length);
			return f.call(with);
		}
		throw new LuaError(where + ": attempt to call a " + type(fn));
	}

	// ------------------------------------------------------------------ the machine

	final Table globals = new Table();
	private final java.util.function.Function<String, String> sources;
	private final Map<String, Object> loaded = new HashMap<>();

	/** sources: what `require(name)` reads (a script's text, or null). */
	SmpLua(final java.util.function.Function<String, String> sources) {
		this.sources = sources;
		Table math = new Table();
		fn(math, "cos", a -> Math.cos(number(arg(a, 0))));
		fn(math, "sin", a -> Math.sin(number(arg(a, 0))));
		fn(math, "abs", a -> Math.abs(number(arg(a, 0))));
		fn(math, "floor", a -> Math.floor(number(arg(a, 0))));
		fn(math, "ceil", a -> Math.ceil(number(arg(a, 0))));
		fn(math, "sqrt", a -> Math.sqrt(number(arg(a, 0))));
		fn(math, "exp", a -> Math.exp(number(arg(a, 0))));
		fn(math, "fmod", a -> number(arg(a, 0)) % number(arg(a, 1)));
		fn(math, "max", a -> {
			double m = number(arg(a, 0));
			for (Object o : a) {
				m = Math.max(m, number(o));
			}
			return m;
		});
		fn(math, "min", a -> {
			double m = number(arg(a, 0));
			for (Object o : a) {
				m = Math.min(m, number(o));
			}
			return m;
		});
		fn(math, "random", a -> {
			if (a.length == 0) {
				return Math.random();
			}
			double lo = a.length > 1 ? number(a[0]) : 1, hi = number(a[a.length > 1 ? 1 : 0]);
			return lo + Math.floor(Math.random() * (hi - lo + 1));
		});
		math.rawSet("pi", Math.PI);
		math.rawSet("huge", Double.POSITIVE_INFINITY);
		globals.rawSet("math", math);
		globals.rawSet("_G", globals);
		fn(globals, "type", a -> type(arg(a, 0)));
		fn(globals, "tostring", a -> str(arg(a, 0)));
		fn(globals, "tonumber", a -> tonumber(arg(a, 0)));
		fn(globals, "rawget", a -> table(a, 0).raw(arg(a, 1)));
		fn(globals, "rawset", a -> {
			table(a, 0).rawSet(arg(a, 1), arg(a, 2));
			return a[0];
		});
		fn(globals, "setmetatable", a -> {
			table(a, 0).meta = (Table) arg(a, 1);
			return a[0];
		});
		fn(globals, "getmetatable", a -> a.length > 0 && a[0] instanceof Table t ? t.meta : null);
		fn(globals, "print", a -> {
			StringBuilder b = new StringBuilder("[smp] lua:");
			for (Object o : a) {
				b.append(' ').append(str(o));
			}
			System.out.println(b);
			return null;
		});
		fn(globals, "error", a -> {
			throw new LuaError(str(arg(a, 0)));
		});
		fn(globals, "require", a -> require(str(arg(a, 0))));
		globals.rawSet("next", (Fn) a -> next(table(a, 0), arg(a, 1)));
		globals.rawSet("pairs", (Fn) a -> {
			Table t = table(a, 0);
			java.util.Iterator<Object> keys = t.keys().iterator();
			return new Object[] {(Fn) b -> {
				while (keys.hasNext()) {
					Object k = keys.next(), v = t.raw(k);
					if (v != null) {
						return new Object[] {k, v};
					}
				}
				return NONE;
			}, t, null};
		});
		globals.rawSet("ipairs", (Fn) a -> new Object[] {(Fn) b -> {
			double i = number(b[1]) + 1;
			Object v = ((Table) b[0]).get(i);
			return v == null ? NONE : new Object[] {i, v};
		}, table(a, 0), 0.0});
	}

	private static Object[] next(final Table t, final Object after) {
		List<Object> keys = t.keys();
		int i = after == null ? 0 : keys.indexOf(after) + 1;
		return i < keys.size() ? new Object[] {keys.get(i), t.raw(keys.get(i))} : NONE;
	}

	private interface Simple {
		Object call(Object[] a);
	}

	private static void fn(final Table t, final String name, final Simple f) {
		t.rawSet(name, (Fn) a -> new Object[] {f.call(a)});
	}

	private static Object arg(final Object[] a, final int i) {
		return i < a.length ? a[i] : null;
	}

	private static Table table(final Object[] a, final int i) {
		if (arg(a, i) instanceof Table t) {
			return t;
		}
		throw new LuaError("table expected, got " + type(arg(a, i)));
	}

	/** A script's return value; each script runs once per machine, like Lua's own require. */
	Object require(final String name) {
		if (!loaded.containsKey(name)) {
			String source = sources.apply(name);
			if (source == null) {
				throw new LuaError("module '" + name + "' not found");
			}
			loaded.put(name, run(name, source));
		}
		return loaded.get(name);
	}

	Object run(final String chunk, final String source) {
		Parser p = new Parser(chunk, source);
		Stat[] body = p.blockUntil();
		if (p.peek().type != T.EOF) {
			throw p.error("end of file expected");
		}
		return first(new Closure(p.scope, 0, body).fn(new Cell[0]).call(NONE));
	}
}
