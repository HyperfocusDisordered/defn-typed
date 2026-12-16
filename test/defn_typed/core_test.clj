(ns defn-typed.core-test
  "Runs the in/out cases written next to defn-typed.core's own functions (one `<ns>--<fn>-inout`
   test per function with cases). Below them: the pair format itself, what `defn-typed` and `defmeta`
   expand to, and their release form."
  (:require [defn-typed.core :as core :refer [defn-typed defnt defmeta]]
            [clj-kondo.core :as kondo]
            [clojure.repl]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clojure.walk]
            [malli.clj-kondo :as mc]
            [malli.instrument :as mi]))

(core/deftests! 'defn-typed.core)
(core/deftests! 'defn-typed.api-cases)

(defmeta padded
  {:doc "a + b, b defaulting to 2."
   :inout-tests [[{:a 1}      3]
                 [{:a 1 :b 5} 6]]})

(defn-typed padded
  {:a :int
   :b [:int {:default 2}]} -> :int

  (+ a b))

(defn- incremented
  {:inout-tests [[[1] 2]
                 [[5] 6]]}
  [n]
  (inc n))

(deftest pairs-are-the-cases
  (testing "registered pairs and attr-map pairs read as [i args expected]"
    (is (= [[0 [{:a 1}] 3] [1 [{:a 1 :b 5}] 6]] (vec (core/var-cases #'padded))))
    (is (= [[0 [1] 2] [1 [5] 6]] (vec (core/var-cases #'incremented)))))
  (testing "check-var runs them"
    (is (= {:var `padded :cases 2 :failures []} (core/check-var #'padded)))
    (is (= {:var `incremented :cases 2 :failures []} (core/check-var #'incremented)))))

(deftest a-case-that-is-not-a-pair-throws
  (doseq [bad [[[[1] 2 3]] [[[1]]] [[1 2]] [nil] '([[1] 2])]]
    (let [e (try (core/register-tests! #'incremented bad) nil
                 (catch clojure.lang.ExceptionInfo e e))]
      (is (some? e) (pr-str bad))
      (is (re-find #"incremented" (str (ex-message e))) (pr-str bad))))
  (core/register-tests! #'incremented [[[1] 2]])
  (swap! core/registry dissoc `incremented))

(deftest defn-typed-expansion
  (testing "the input map turns into [:map …], def'd as <name>-props and referenced from :malli/schema"
    (is (= [:map [:a :int] [:b {:optional true} [:int {:default 2}]]] padded-props))
    (is (= [:=> [:cat padded-props] :int] (:malli/schema (meta #'padded))))
    (is (= "a + b, b defaulting to 2." (:doc (meta #'padded))))
    (is (= '([{:keys [a b]}]) (:arglists (meta #'padded)))))
  (testing "the arglist is the rows as a destructuring map, so doc shows the inputs; a qualified key reads as its binding"
    (is (str/includes? (with-out-str (clojure.repl/doc padded)) "([{:keys [a b]}])"))
    (is (= ''([{:keys [a x/b]}])
           (:arglists (nth (nth (macroexpand-1 '(defn-typed.core/defn-typed f {:a :int :x/b :int} -> :any a)) 5) 2)))))
  (testing "a map without metadata turns into a bare [:map …] in entry order; `key [props schema]` is a row with props; every row key is a local, a qualified key by its name"
    (let [expansion (macroexpand-1 '(defn-typed.core/defn-typed f {:a :int :x/b [{:optional true} :int]} -> :any [a b]))]
      (is (= '(def f-props [:map [:a :int] [:x/b {:optional true} :int]]) (second expansion)))
      (is (= '{:keys [a x/b]} (first (second (last (nth expansion 5))))))))
  (testing "a row whose type carries :default gets {:optional true} (nested maps too); `key [{:optional true} schema]` stays as written"
    (is (= '(def f-props [:map [:a {:optional true} [:int {:min 1 :default 1}]]
                          [:c {:optional true} [:maybe :int]]
                          [:n [:map [:d {:optional true} [:string {:default "x"}]]]]])
           (second (macroexpand-1 '(defn-typed.core/defn-typed f {:a [:int {:min 1 :default 1}]
                                                                  :c [{:optional true} [:maybe :int]]
                                                                  :n [:map [:d [:string {:default "x"}]]]} -> :any a))))))
  (testing "a value vector not led by a map is the row's schema"
    (is (= '(def f-props [:map [:a [:maybe :int]]])
           (second (macroexpand-1 '(defn-typed.core/defn-typed f {:a [:maybe :int]} -> :any a))))))
  (testing "a vector returned as the value is the body, not an argument vector"
    (is (some? (macroexpand-1 '(defn-typed.core/defn-typed f {:a :int} -> :any [:div a]))))
    (is (some? (macroexpand-1 '(defn-typed.core/defn-typed f {:a :int} -> :any [comp {:x a}])))))
  (testing "defaults come from the row type's own props; the absent key is filled"
    (is (= 3 (padded {:a 1})))
    (is (= 6 (padded {:a 1 :b 5}))))
  (testing "a docstring, an input that is not one map (a vector, [:map …], a symbol, two forms), metadata on the input map, no rows, a non-keyword key, a bad [props schema], :default in a row's entry props (nested included), an argument vector, a missing ->, or nothing after ->, fails at compile time naming the fn"
    (doseq [[form message] [['(defn-typed.core/defn-typed f "doc" {:a :int} -> :any a) #"docstring goes to defmeta"]
                            ['(defn-typed.core/defn-typed f [[:a :int]] -> :any a) #"the input is a map: \{key schema …\}"]
                            ['(defn-typed.core/defn-typed f [:map [:a :int]] -> :any a) #"the input is a map"]
                            ['(defn-typed.core/defn-typed f some-props -> :any a) #"the input is a map"]
                            ['(defn-typed.core/defn-typed f {:a :int} {:b :int} -> :any a) #"the input is a map"]
                            ['(defn-typed.core/defn-typed f -> :any a) #"no input rows"]
                            ['(defn-typed.core/defn-typed f {} -> :any a) #"no input rows in the map"]
                            ['(defn-typed.core/defn-typed f ^{:as row} {:a :int} -> :any a) #"metadata on the argument table is not supported"]
                            ['(defn-typed.core/defn-typed f ^:private {:a :int} -> :any a) #"metadata on the argument table is not supported"]
                            ['(defn-typed.core/defn-typed f {"a" :int} -> :any a) #"a key of the input map is a keyword, got \"a\""]
                            ['(defn-typed.core/defn-typed f {:a [{:optional true}]} -> :any a) #"a row with props is :a \[props schema\]"]
                            ['(defn-typed.core/defn-typed f {:a [{:optional true :default 1} :int]} -> :any a) #":a · put :default into the schema's props: \[:int \{:default v\}\]$"]
                            ['(defn-typed.core/defn-typed f {:a [{:default 1} :int] :n [:map [:c {:default 2} :int]]} -> :any a) #":a, :n :c · put :default into the schema's props"]
                            ['(defn-typed.core/defn-typed f {:a :int} -> :any [{:keys [a]}] a) #"args are bound from the rows"]
                            ['(defn-typed.core/defn-typed f {:a :int} -> :any [m] m) #"args are bound from the rows"]
                            ['(defn-typed.core/defn-typed f {:a :int} => :any a) #"expected ->"]
                            ['(defn-typed.core/defn-typed f {:a :int} ->) #"no output schema after ->"]]]
      (is (re-find (re-pattern (str "^defn-typed f: .*" message))
                   (try (pr-str (macroexpand-1 form))
                        (catch Exception e (ex-message (or (ex-cause e) e)))))
          (pr-str form)))))

(deftest defmeta-expansion
  (testing "defmeta above the defn-typed: :doc and the other keys are var metadata, the [in expected] pairs are the registered cases"
    (is (= "a + b, b defaulting to 2." (:doc (meta #'padded))))
    (is (not (contains? (meta #'padded) :inout-tests)))
    (is (= {:var `padded :cases 2 :failures []} (core/check-var #'padded))))
  (testing "defmeta declares the name, so it precedes the definition"
    (is (= '(clojure.core/declare later) (second (macroexpand-1 '(defn-typed.core/defmeta later {:doc "x"}))))))
  (testing "a non-map fails at compile time naming the fn"
    (is (re-find #"^defmeta padded: the metadata must be a map literal"
                 (try (pr-str (macroexpand-1 '(defn-typed.core/defmeta padded [:doc "x"])))
                      (catch Exception e (ex-message (or (ex-cause e) e)))))))
  (testing "a pair is [in expected]: in is the one argument, a vector in included; anything else throws naming the var"
    (is (= [[[{:a 1}] 3] [[[1 2]] 3]] (core/single-arg-pairs `padded [[{:a 1} 3] [[1 2] 3]])))
    (doseq [bad [[[1 2 3]] [[1]] [1] '([1 2])]]
      (is (re-find #"padded defmeta cases must be a vector of \[in expected\] pairs"
                   (try (core/single-arg-pairs `padded bad) nil
                        (catch Exception e (ex-message e))))
          (pr-str bad)))))

(def symslot-opts {:default 3})
(def symslot-type [:int {:default 7}])

(defn-typed symslot {:q [:int symslot-opts] :k symslot-type} -> :any
  [q k]
)

(defn-typed cart-total {
  :items [:sequential [:map [:price [:int {:min 1}]] [:qty [:int {:min 1 :default 1}]]]]
} -> :int
  (reduce + 0 (map (fn [{:keys [price qty]}] (* price qty)) items))
)

(deftest defaults-inside-sequences-are-optional
  (testing "a map row with a default inside a :sequential / :vector / :maybe row is marked {:optional true} in <name>-props, at any depth"
    (is (= [:map [:items [:sequential [:map [:price [:int {:min 1}]] [:qty {:optional true} [:int {:min 1 :default 1}]]]]]]
           cart-total-props))
    (is (= '(def f-props [:map [:o [:vector [:map [:l [:sequential [:maybe [:map [:q {:optional true} [:int {:default 1}]]]]]]]]]])
           (second (macroexpand-1 '(defn-typed.core/defn-typed f {:o [:vector [:map [:l [:sequential [:maybe [:map [:q [:int {:default 1}]]]]]]]]} -> :any o))))))
  (testing "a row with no default inside is destructured, not read at call time: a predicate symbol (number?, map?) carries no default"
    (doseq [row '[[:maybe number?] [:vector map?] [:sequential [:map [:a :int]]] number?]]
      (let [expansion (macroexpand-1 (list 'defn-typed.core/defn-typed 'f {:a row} '-> :any 'a))]
        (is (not-any? #{`core/row-value} (tree-seq coll? seq expansion))
            (pr-str row)))))
  (testing "a row with a default inside a :sequential row is read at call time"
    (let [expansion (macroexpand-1 '(defn-typed.core/defn-typed f {:a [:sequential [:map [:q [:int {:default 1}]]]]} -> :any a))]
      (is (some #{`core/row-value} (tree-seq coll? seq expansion)))))
  (testing ":default in the entry props of a map row inside a :sequential row fails at compile time naming its path"
    (is (re-find #"^defn-typed f: :items :qty · put :default into the schema's props"
                 (try (pr-str (macroexpand-1 '(defn-typed.core/defn-typed f {:items [:sequential [:map [:qty {:default 1} :int]]]} -> :any items)))
                      (catch Exception e (ex-message (or (ex-cause e) e))))))))

(deftest defn-typed-schema-is-instrumented
  (mi/collect! {:ns ['defn-typed.core-test]})
  (mi/instrument! {:filters [(mi/-filter-ns 'defn-typed.core-test)]})
  (try
    (testing "a good call passes (a defaulted key may be absent: the macro made its row :optional), a real map's key beyond the rows passes (the map is open), a wrong type is rejected as :malli.core/invalid-input"
      (is (= 3 (padded {:a 1})))
      (is (= 6 (padded {:a 1 :b 5})))
      (let [m {:a 1 :c 3}]
        (is (= 3 (padded m))))
      (let [m {:a "x"}
            data (try (padded m) nil
                      (catch clojure.lang.ExceptionInfo e (assoc (ex-data e) :message (ex-message e))))]
        (is (= :malli.core/invalid-input (:type data)))
        (is (= [{:a "x"}] (vec (:args (:data data)))))
        (testing "malli-reasons: one `<key path> · <message> · got <value>` line per failing key"
          (is (= [":a · should be an integer · got \"x\""] (core/malli-reasons (core/malli-fns) data))))))
    (testing "an item of a :sequential row may leave its defaulted key out (a real map, instrumented); a wrong item type is rejected naming its path"
      (let [m {:items [{:price 100}]}]
        (is (= 100 (cart-total m))))
      (let [m {:items [{:price 100} {:price "x"}]}
            data (try (cart-total m) nil
                      (catch clojure.lang.ExceptionInfo e (ex-data e)))]
        (is (= :malli.core/invalid-input (:type data)))
        (is (= [":items 1 :price · should be an integer · got \"x\""] (core/malli-reasons (core/malli-fns) data)))))
    (testing "a row whose props slot or type is a symbol and carries a default is optional in <name>-props, so an instrumented call may leave it out"
      (is (= [:map [:q {:optional true} [:int {:default 3}]] [:k {:optional true} [:int {:default 7}]]] symslot-props))
      (is (= [3 7] (symslot {}))))
    (finally
      (mi/unstrument! {:filters [(mi/-filter-ns 'defn-typed.core-test)]}))))

(deftest check-api
  (testing "check-ns = check-var over a namespace's registered vars and its vars carrying cases"
    (is (= {`incremented 2 `padded 2 `shorter 2 `first-of 2}
           (into {} (map (juxt :var :cases)) (core/check-ns 'defn-typed.core-test)))))
  (testing "registered-vars lists what defmeta registered; undefined-metas names a defmeta nothing defined"
    (is (some #{#'padded} (core/registered-vars 'defn-typed.core-test)))
    (binding [*ns* (the-ns 'defn-typed.core-test)]
      (eval '(defn-typed.core/defmeta nowhere {:doc "x"})))
    (try
      (is (= ['defn-typed.core-test/nowhere] (vec (core/undefined-metas 'defn-typed.core-test))))
      (finally
        (swap! core/registry dissoc 'defn-typed.core-test/nowhere)
        (ns-unmap 'defn-typed.core-test 'nowhere))))
  (testing "forget-ns! drops a namespace's cases, the registered ones and the attr-map ones"
    (binding [*ns* (create-ns 'defn-typed.scratch)]
      (refer-clojure)
      (eval '(do (defn-typed.core/defmeta one {:inout-tests [[1 2]]})

                 (defn one [n] (inc n))
                 (defn two {:inout-tests [[[1] 2]]} [n] (inc n)))))
    (try
      (is (= [1 1] (mapv :cases (core/check-ns 'defn-typed.scratch))))
      (core/forget-ns! 'defn-typed.scratch)
      (is (= [] (core/check-ns 'defn-typed.scratch)))
      (finally (remove-ns 'defn-typed.scratch)))))

(deftest deftests-per-namespace
  (testing "deftests! names each test <ns>--<fn>-inout: functions of one name in two namespaces get two tests in the collecting ns, each running its own cases"
    (let [collector (create-ns 'defn-typed.twin-tests)]
      (try
        (binding [*ns* collector]
          (run! core/deftests! '[defn-typed.twin-a defn-typed.twin-b]))
        (is (= '[defn-typed.twin-a--same-inout defn-typed.twin-b--same-inout]
               (sort (keys (ns-interns collector)))))
        (is (= {:test 2 :pass 3 :fail 0 :error 0}
               (binding [clojure.test/*report-counters* (ref clojure.test/*initial-report-counters*)]
                 (clojure.test/test-vars (vals (ns-interns collector)))
                 (select-keys @clojure.test/*report-counters* [:test :pass :fail :error]))))
        (finally (remove-ns 'defn-typed.twin-tests))))))

(defn- malli-symbols
  "Symbols of form (at any depth) whose namespace is a malli one."
  [form]
  (filterv #(and (symbol? %) (some-> (namespace %) (str/starts-with? "malli")))
           (tree-seq coll? seq form)))

(defn- with-cljs-compiler
  "Calls (f compiler) with cljs.env/*compiler* holding a fake compiler atom whose :optimizations is
   optimizations (what the cljs analyzer binds around a compile), then removes cljs.env and the
   namespaces ns-syms."
  [optimizations ns-syms f]
  (let [compiler (atom {:options {:optimizations optimizations}})]
    (intern (create-ns 'cljs.env) '*compiler* compiler)
    (try (f compiler)
         (finally (remove-ns 'cljs.env)
                  (run! remove-ns ns-syms)))))

(deftest release-form
  (testing "defn-typed expands to (def <name>-props …) + (declare <name>) + the positional defn holding the body + (instrumented-before! '<name>) + a plain clojure.core/defn whose attr-map holds constants only + (attach-call-meta! #'<name> <out-schema> <expander>), the var's :malli/schema and :inline + (keep-instrumented! #'<name>) + (signature! #'<name> …): no malli symbol, so nothing loads malli until a dev/test loader collects and instruments"
    (let [expansion (macroexpand-1 '(defn-typed.core/defn-typed f {:a :int} -> :int a))]
      (is (= ['do 'def 'clojure.core/declare 'clojure.core/defn 'defn-typed.core/instrumented-before! 'clojure.core/defn
              'defn-typed.core/attach-call-meta! 'defn-typed.core/keep-instrumented! 'defn-typed.core/signature!]
             (cons (first expansion) (map first (rest expansion)))))
      (is (= `(quote ~(symbol (str *ns*) "f")) (second (nth expansion 4))))
      (is (= '(var f) (second (nth expansion 6))))
      (is (= '(var f) (second (nth expansion 7))))
      (is (= '(var f) (second (nth expansion 8))))
      (is (= '(clojure.core/declare f) (nth expansion 2)))
      (is (= '(clojure.core/defn f--positional {:no-doc true} [a] a) (nth expansion 3)))
      (is (= #{:arglists :inline-arities} (set (keys (nth (nth expansion 5) 2)))) "the defn's attr-map: constants")
      (is (= [:int] (take 1 (drop 2 (nth expansion 6)))) "the output schema, which attach-call-meta! wraps into :malli/schema")
      (is (= [] (malli-symbols expansion)))))
  (testing "a name already declared and not defined (a defmeta's declare, or a plain one) gets no second declare; a defined name does"
    (let [ns-sym 'defn-typed.declare-probe
          declares? (fn [] (binding [*ns* (create-ns ns-sym)]
                             (boolean (some #{'(clojure.core/declare g)}
                                            (macroexpand-1 '(defn-typed.core/defn-typed g {:a :int} -> :int a))))))
          in-probe (fn [form] (binding [*ns* (the-ns ns-sym)] (eval form)))]
      (try
        (is (true? (declares?)))
        (in-probe '(clojure.core/declare g))
        (is (false? (declares?)))
        (in-probe '(clojure.core/defn g [m] m))
        (is (true? (declares?)) "a reload: the declare clears the old definition's metadata, :inline included")
        (finally (remove-ns ns-sym)))))
  (testing "a cljs dev build (not :advanced) interns the call-site macro too, and records it as the ns's own :use-macros"
    (with-cljs-compiler :none ['fx1.dev-cljs]
      (fn [compiler]
        (let [expansion (@#'defn-typed '(defn-typed h {:a :int} -> :int a) {:ns {:name 'fx1.dev-cljs}}
                         'h '{:a :int} '-> :int 'a)]
          (is (= 'do (first expansion)))
          (is (true? (:macro (meta (ns-resolve 'fx1.dev-cljs 'h)))))
          (is (= 'fx1.dev-cljs (get-in @compiler [:cljs.analyzer/namespaces 'fx1.dev-cljs :use-macros 'h])))))))
  (testing "defmeta: in cljs every registration is under goog.DEBUG, so a release build (goog.DEBUG false) drops the cases, the :meta and #'f; in clj it registers at load"
    (with-cljs-compiler :none ['app.core]
     (fn [_]
      (let [expand #(@#'defmeta '(defmeta g {}) %1 'g '{:doc "x" :inout-tests [[1 2]]})
          debug-gated? #(and (seq? %) (= 'clojure.core/when (first %)) (= 'goog.DEBUG (second %)))
          cljs (expand {:ns {:name 'app.core}})
          clj (expand nil)]
      (testing "the defn-typed below it runs the cases at load under goog.DEBUG in cljs, plainly in clj"
        (let [inout-call (fn [env] (some #(when (and (seq? %) (some (fn [f] (and (seq? f) (= `core/inout-check! (first f))))
                                                                      (tree-seq seq? seq %)))
                                             %)
                                         (rest (@#'defn-typed '(defn-typed g {:a :int} -> :int a) env 'g '{:a :int} '-> :int 'a))))]
          (is (debug-gated? (inout-call {:ns {:name 'app.core}})))
          (is (= `core/inout-check! (first (inout-call nil))))))
      (swap! @#'core/pending-meta dissoc 'app.core/g `g)
      (is (= 2 (count (filter debug-gated? cljs))))
      (is (= [] (filter debug-gated? clj)))
      (is (= [] (malli-symbols cljs) (malli-symbols clj))))))))

(defn- hook-findings
  "[row message] of each clj-kondo finding for code (a refer the snippet leaves unused, row 1, not
   included), linted with the exported hooks only; with fields, (fields finding) of each."
  ([code] (hook-findings code (juxt :row :message)))
  ([code fields]
   (->> (with-in-str (str "(ns k (:require [defn-typed.core :refer [defn-typed defnt defmeta]]))\n" code)
          (kondo/run! {:lint ["-"] :lang :clj :cache false
                       :config-dir "resources/clj-kondo.exports/io.github.hyperfocusdisordered/defn-typed"}))
        :findings
        (remove #(= 1 (:row %)))
        (mapv fields))))

(deftest malformed-forms
  (testing "the clj-kondo hook reports a malformed form as a finding naming the problem, and the file's other findings stay"
    (let [others [3 "k/g is called with 2 args but expects 1"]
          lint #(hook-findings (str "(defn g [x] x)\n(g 1 2)\n" %))]
      (is (= [others [4 "defmeta: the first argument must be the function's name"]]
             (lint "(defmeta 5 {:doc \"x\"})")))
      (is (= [others [4 "defn-typed: the first argument must be the function's name"]]
             (lint "(defn-typed)")))
      (is (= [others [4 "defn-typed: the input map has a key without a schema: {key schema …}"]]
             (lint "(defn-typed f {:a :int :b} -> :any a)")))
      (is (= [others [4 "defn-typed: :x/b and :y/b both bind b"]]
             (lint "(defn-typed f {:x/b :int :y/b :int} -> :any b)")))
      (is (= [others [4 "defn-typed: metadata on the argument table is not supported; declare data as a row, e.g. {:row :map}"]]
             (lint "(defn-typed f ^{:closed true} {:a :int} -> :any a)")))
      (is (= [others [4 "defn-typed: :items :qty · put :default into the schema's props: [:int {:default v}]"]]
             (lint "(defn-typed f {:items [:sequential [:map [:qty {:default 1} :int]]]} -> :any items)")))))
  (testing "the macro throws a compile error naming the same problem (an odd map literal is the reader's error)"
    (let [error #(try (macroexpand-1 %) (catch Exception e (ex-message (or (ex-cause e) e))))]
      (is (= "defmeta 5: the first argument must be the function's name" (error '(defn-typed.core/defmeta 5 {:doc "x"}))))
      (is (= "defn-typed: the first argument must be the function's name, got nothing" (error '(defn-typed.core/defn-typed))))
      (is (= "defn-typed f: :x/b and :y/b both bind b" (error '(defn-typed.core/defn-typed f {:x/b :int :y/b :int} -> :any b))))
      (is (= "defn-typed f: metadata on the argument table is not supported; declare data as a row, e.g. {:row :map}"
             (error '(defn-typed.core/defn-typed f ^{:closed true} {:a :int} -> :any a))))
      (is (= "Map literal must contain an even number of forms"
             (try (read-string "(defn-typed f {:a :int :b} -> :any a)") (catch Exception e (ex-message e))))))))

(defmeta shorter
  {:doc "a + b under the short name, b defaulting to 2."
   :inout-tests [[{:a 1}      3]
                 [{:a 1 :b 5} 6]]})

(defnt shorter {
  :a :int
  :b [:int {:default 2}]
} -> :int
  (+ a b)
)

(defn- gensyms-numbered
  "form with every gensym'd symbol (`m1234`, `arg__1234__auto__`) renamed by order of first
   appearance, so two expansions compare equal iff they differ only in gensym numbers."
  [form]
  (let [seen (atom {})]
    (clojure.walk/postwalk
     (fn [x]
       (if-let [[_ prefix] (and (symbol? x) (nil? (namespace x)) (re-matches #"(.*?)\d+(?:__auto__)?" (name x)))]
         (or (@seen x) ((swap! seen assoc x (symbol (str prefix "#" (count @seen)))) x))
         x))
     form)))

(deftest defnt-is-defn-typed
  (testing "(defnt …) expands to exactly what (defn-typed …) of the same form expands to (gensym numbers aside)"
    (let [expand #(binding [*ns* (the-ns 'defn-typed.core-test)]
                    (macroexpand-1 (list* % 'f '({:a :int :b [:int {:default 2}]} -> :int (+ a b)))))
          typed (expand 'defn-typed.core/defn-typed)]
      (is (= (gensyms-numbered typed) (gensyms-numbered (expand 'defn-typed.core/defnt))))
      (is (not= typed (gensyms-numbered typed)) "the expansion holds gensyms: the renaming is what makes them comparable")))
  (testing "a defnt function is a defn-typed function: <name>-props, :malli/schema, the defmeta's :doc and cases, defaults"
    (is (= [:map [:a :int] [:b {:optional true} [:int {:default 2}]]] shorter-props))
    (is (= [:=> [:cat shorter-props] :int] (:malli/schema (meta #'shorter))))
    (is (= "a + b under the short name, b defaulting to 2." (:doc (meta #'shorter))))
    (is (= {:var `shorter :cases 2 :failures []} (core/check-var #'shorter)))
    (is (= 3 (shorter {:a 1}))))
  (testing "defnt is a macro whose compile errors are defn-typed's"
    (is (:macro (meta #'defnt)))
    (let [error #(try (macroexpand-1 %) (catch Exception e (ex-message (or (ex-cause e) e))))]
      (is (= (error '(defn-typed.core/defn-typed)) (error '(defn-typed.core/defnt))))
      (is (= "defn-typed f: :x/b and :y/b both bind b" (error '(defn-typed.core/defnt f {:x/b :int :y/b :int} -> :any b))))))
  (testing "the exported clj-kondo hooks lint (defnt …) as (defn-typed …): the same findings"
    (doseq [form ["(%s f {\"a\" :int} -> :any a)"
                  "(%s f {:a :int} -> :int b)"
                  "(%s f {:a :int} -> :int a)\n(f {:a 1} 2)"]]
      (let [typed (hook-findings (format form "defn-typed"))]
        (is (seq typed) form)
        (is (= typed (hook-findings (format form "defnt"))) form)))))

(defmeta first-of
  {:doc "Первый элемент списка — того же типа, что его элементы."
   :inout-tests [[{:xs [3 4]} 3]
                 [{:xs []}    nil]]})

(defn-typed first-of [T] {:xs [:sequential T]} -> [:maybe T]
  (first xs)
)

(deftest type-variables
  (testing "each type variable is [:any {:defn-typed/type-var \"T\"}] in every schema of the signature: <name>-props, :malli/schema"
    (is (= [:map [:xs [:sequential [:any {:defn-typed/type-var "T"}]]]] first-of-props))
    (is (= [:=> [:cat first-of-props] [:maybe [:any {:defn-typed/type-var "T"}]]] (:malli/schema (meta #'first-of)))))
  (testing "the expansion is the one of the signature with that schema written in each type variable's place, at any depth"
    (let [expand #(binding [*ns* (the-ns 'defn-typed.core-test)] (gensyms-numbered (macroexpand-1 %)))
          t [:any {:defn-typed/type-var "T"}]]
      (is (= (expand (list 'defn-typed.core/defn-typed 'g {:xs [:sequential t] :n [:tuple t :int] :m [:map-of :keyword t]}
                           '-> [:maybe t] '(first xs)))
             (expand '(defn-typed.core/defn-typed g [T] {:xs [:sequential T] :n [:tuple T :int] :m [:map-of :keyword T]}
                        -> [:maybe T] (first xs)))))))
  (testing "malli reads :any: the cases pass; instrumented, items of any type go through and a value that is not a sequence does not; clj-kondo's type is the one of :any"
    (is (= {:var `first-of :cases 2 :failures []} (core/check-var #'first-of)))
    (mi/collect! {:ns ['defn-typed.core-test]})
    (mi/instrument! {:filters [(mi/-filter-var #{#'first-of})]})
    (try
      (let [strings {:xs ["a" "b"]}
            number {:xs 5}]
        (is (= "a" (first-of strings)))
        (is (= :malli.core/invalid-input (:type (try (first-of number) nil (catch clojure.lang.ExceptionInfo e (ex-data e)))))))
      (finally
        (mi/unstrument! {:filters [(mi/-filter-var #{#'first-of})]})))
    (is (= (mc/transform [:map [:xs [:sequential :any]]]) (mc/transform first-of-props))))
  (testing "a vector that is not distinct symbols, or a type variable no schema uses, fails at compile time naming the fn"
    (let [error #(try (macroexpand-1 %) (catch Exception e (ex-message (or (ex-cause e) e))))]
      (is (= "defn-typed f: no schema of the signature uses the type variable U"
             (error '(defn-typed.core/defn-typed f [T U] {:xs [:sequential T]} -> T (first xs)))))
      (is (= "defn-typed f: no schema of the signature uses the type variables U V"
             (error '(defn-typed.core/defn-typed f [T U V] {:xs [:sequential T]} -> T (first xs)))))
      (is (= "defn-typed f: the type variables are a vector of distinct symbols, got [T 1]"
             (error '(defn-typed.core/defn-typed f [T 1] {:xs [:sequential T]} -> T (first xs)))))
      (is (= "defn-typed f: the type variables are a vector of distinct symbols, got [T T]"
             (error '(defn-typed.core/defn-typed f [T T] {:xs [:sequential T]} -> T (first xs)))))
      (is (= "defn-typed f: the type variables are a vector of distinct symbols, got []"
             (error '(defn-typed.core/defn-typed f [] {:xs :int} -> :int xs))))
      (is (= "defn-typed f: the input is a map: {key schema …}"
             (error '(defn-typed.core/defn-typed f [T] -> T 1))))))
  (testing "the clj-kondo hook lints the type variables as :any and reports the same problems"
    (is (= [] (hook-findings "(defn-typed first-of [T] {:xs [:sequential T]} -> [:maybe T]\n  (first xs)\n)\n(first-of {:xs [1]})")))
    (is (= [[2 "defn-typed: no schema of the signature uses the type variable U"]]
           (hook-findings "(defn-typed f [T U] {:xs [:sequential T]} -> T (first xs))")))
    (is (= [[2 "defn-typed: the type variables are a vector of distinct symbols, got [T 1]"]]
           (hook-findings "(defn-typed f [T 1] {:xs [:sequential T]} -> T (first xs))")))))

(def ^:private order-fixture
  "Namespace k (after hook-findings' ns line): a defn-typed under its defmeta whose body leaves
   :discount unread (kondo's unused binding), and one whose recur targets the function; then namespace k2 calling the first
   with a map and positionally."
  (str/join "\n" ["(defmeta order-total"
                  "  {:doc \"Order total.\""
                  "   :inout-tests [[{:price 100} 100]]})"
                  ""
                  "(defn-typed order-total {"
                  "  :price    :int"
                  "  :qty      [:int {:default 1}]"
                  "  :discount [:int {:default 0}]"
                  "} -> :int"
                  "  (* price qty)"
                  ")"
                  ""
                  "(defn-typed countdown {:n :int :acc :int} -> :int"
                  "  (if (pos? n) (recur {:n (dec n) :acc (inc acc)}) acc)"
                  ")"
                  ""
                  "(ns k2 (:require [k :refer [order-total order-total--positional countdown]]))"
                  "[(order-total {:price 100 :qty 2}) (order-total--positional 100 2 0) (countdown {:n 3 :acc 0})]"]))

(deftest kondo-hook-lints-the-expansion
  (testing "the exported hooks define <name>-props, name and <name>--positional: a positional call from another namespace resolves, a (recur {…}) in a body kept in name reports nothing; a row the body never reads is kondo's unused binding, at its key"
    (is (= [[9 3 :unused-binding "unused binding discount"]]
           (hook-findings order-fixture (juxt :row :col :type :message)))))
  (testing "a row a body kept in name never reads: the same finding"
    (is (= [[2 24 :unused-binding "unused binding c"]]
           (hook-findings "(defn-typed h {:a :int :c :int} -> :int (if (pos? a) (recur {:a (dec a) :c 1}) a))"
                          (juxt :row :col :type :message)))))
  (testing "the defn the hook emits carries the defmeta's :doc (clojure-lsp hover reads the analysis)"
    (is (= {'order-total "Order total." 'countdown nil}
           (->> (with-in-str (str "(ns k (:require [defn-typed.core :refer [defn-typed defnt defmeta]]))\n" order-fixture)
                  (kondo/run! {:lint ["-"] :lang :clj :cache false :config {:analysis true}
                               :config-dir "resources/clj-kondo.exports/io.github.hyperfocusdisordered/defn-typed"}))
                :analysis :var-definitions
                (filter #(and (= 'k (:ns %)) ('#{order-total countdown} (:name %))))
                (map (juxt :name :doc))
                (into {})))))
  (testing "a positional call with the wrong arity is one :invalid-arity finding"
    (is (= [[9 :unused-binding "unused binding discount"]
            [20 :invalid-arity "k/order-total--positional is called with 1 arg but expects 3"]]
           (hook-findings (str order-fixture "\n(order-total--positional 100)") (juxt :row :type :message)))))
  (testing "20 rows define <name>--positional; more keep the body in name, as the macro does: no positional var"
    (let [table #(str "{" (str/join " " (map (fn [i] (str ":a" i " :int")) (range 1 (inc %)))) "}")
          sum #(str "(+ " (str/join " " (map (fn [i] (str "a" i)) (range 1 (inc %)))) ")")]
      (is (= [[3 :invalid-arity "k/narrow--positional is called with 1 arg but expects 20"]]
             (hook-findings (str "(defn-typed narrow " (table 20) " -> :int " (sum 20) ")\n(narrow--positional 1)")
                            (juxt :row :type :message))))
      (is (= [[3 :unresolved-symbol "Unresolved symbol: wide--positional"]]
             (hook-findings (str "(defn-typed wide " (table 21) " -> :int " (sum 21) ")\n(wide--positional 1)")
                            (juxt :row :type :message)))))))

(def ^:private reagent-fixture
  "Namespace k (after hook-findings' ns line): Reagent-shaped defn-typed components whose rows the
   body reads only inside a nested fn, a form-2 render fn closing over them or re-destructuring
   the props, and a create-class map's :reagent-render; :unused is named nowhere in its body."
  (str/join "\n" ["(defn create-class [m] m)"
                  ""
                  "(defn-typed closing {:title :string} -> :any"
                  "  (fn [] [:h2 title])"
                  ")"
                  ""
                  "(defn-typed card {:title :string :subtitle :string :unused :int} -> :any"
                  "  (fn [{:keys [title subtitle]}]"
                  "    [:div [:h2 title] [:p subtitle]])"
                  ")"
                  ""
                  "(defn-typed rail {:title :string :items [:sequential :any] :page :any} -> :any"
                  "  (let [node (atom nil)]"
                  "    (create-class"
                  "      {:component-will-unmount (fn [] (reset! node nil))"
                  "       :reagent-render (fn [{:keys [title items]}] [:div {:title title} (count items) @page])}))"
                  ")"]))

(deftest kondo-hook-row-read-in-a-nested-fn
  (testing "a row whose name the body holds anywhere (a form-2 render fn, a create-class map's render fn re-destructuring the props) is read; a row named nowhere in the body is the one unused binding"
    (is (= [[8 52 :unused-binding "unused binding unused"]]
           (hook-findings reagent-fixture (juxt :row :col :type :message))))))

(defn- expand-cljs-defn-typed
  "Expands (defn-typed total …) as the cljs analyzer would in namespace ns-sym; returns the
   call-site expander the expansion interned (it reads the fake compiler bound in cljs.env)."
  [ns-sym]
  (binding [*ns* (the-ns 'defn-typed.core-test)]
    (@#'defn-typed '(defn-typed total {:qty [:int {:min 1}]} -> :int qty) {:ns {:name ns-sym}}
     'total '{:qty [:int {:min 1}]} '-> :int 'qty))
  @(ns-resolve ns-sym 'total))

(defn- expand-call-site
  "[the form the expander returns for (total {:qty q}), what the expansion printed to stderr]."
  [expander ns-sym q]
  (let [err (java.io.StringWriter.)]
    [(binding [*err* err] (expander (list 'total {:qty q}) {:ns {:name ns-sym}} {:qty q})) (str err)]))

(deftest cljs-expander-decides-per-compile
  (testing "a JVM that ran a release (the expander interned) and then compiles in dev: the dev call is checked and stays the plain call"
    (with-cljs-compiler :advanced ['n1.shared-jvm]
      (fn [compiler]
        (let [expander (expand-cljs-defn-typed 'n1.shared-jvm)]
          (let [[form warning] (expand-call-site expander 'n1.shared-jvm 0)]
            (is (= '(total {:qty 0}) form) "release: a wrong literal stays the plain call")
            (is (re-find #"\(total …\) :qty 0 — should be at least 1" warning) "release: checked"))
          (is (= ['(n1.shared-jvm/total--positional 1) ""] (expand-call-site expander 'n1.shared-jvm 1))
              "release: a fitting literal is the positional call")
          (swap! compiler assoc-in [:options :optimizations] :none)
          (let [[form warning] (expand-call-site expander 'n1.shared-jvm 0)]
            (is (= '(total {:qty 0}) form) "dev in the same JVM: the plain call")
            (is (re-find #"\(total …\) :qty 0 — should be at least 1" warning) "dev in the same JVM: checked"))
          (is (= ['(total {:qty 1}) ""] (expand-call-site expander 'n1.shared-jvm 1))
              "dev in the same JVM: a fitting literal stays the plain call"))))))

(deftest cljs-dev-expander-checks-literals
  (testing "a dev build (the compiler's :optimizations is :none) interns the call-site expander: a wrong literal prints the warning, every call stays the plain call"
    (with-cljs-compiler :none ['n2.dev-first]
      (fn [_]
        (let [expander (expand-cljs-defn-typed 'n2.dev-first)
              [form warning] (expand-call-site expander 'n2.dev-first 0)]
          (is (= '(total {:qty 0}) form) "a wrong literal: the plain call")
          (is (re-find #"^WARNING defn-typed .*: \(total …\) :qty 0 — should be at least 1\n$" warning) "a wrong literal: one warning")
          (is (= ['(total {:qty 1}) ""] (expand-call-site expander 'n2.dev-first 1))
              "a fitting literal: the plain call, no warning"))))))

(deftest cljs-dev-expander-follows-literal-check
  (testing "a dev build with the literal check off (the system property): no call-site expander is interned, so shadow-cljs keeps its cache"
    (with-cljs-compiler :none ['n3.dev-off]
      (fn [compiler]
        (System/setProperty "defn-typed.literal-check" "off")
        (try
          (binding [*ns* (the-ns 'defn-typed.core-test)]
            (@#'defn-typed '(defn-typed total {:qty [:int {:min 1}]} -> :int qty) {:ns {:name 'n3.dev-off}}
             'total '{:qty [:int {:min 1}]} '-> :int 'qty))
          (is (nil? (find-ns 'n3.dev-off)))
          (is (nil? (get-in @compiler [:cljs.analyzer/namespaces 'n3.dev-off :use-macros])))
          (finally (System/clearProperty "defn-typed.literal-check"))))))
  (testing "a release build with the literal check off still interns it: the call rewrite needs it"
    (with-cljs-compiler :advanced ['n4.release-off]
      (fn [_]
        (System/setProperty "defn-typed.literal-check" "off")
        (try
          (binding [*ns* (the-ns 'defn-typed.core-test)]
            (@#'defn-typed '(defn-typed total {:qty [:int {:min 1}]} -> :int qty) {:ns {:name 'n4.release-off}}
             'total '{:qty [:int {:min 1}]} '-> :int 'qty))
          (is (some? (find-ns 'n4.release-off)))
          (finally (System/clearProperty "defn-typed.literal-check")))))))

(deftest cljs-pending-vars
  (testing "the vars an in/out case may call before they exist: the declared ones, and — when shadow-cljs recompiles a namespace over the analysis of its earlier compile, where a declare changed nothing — the functions this file's compile has not reached yet"
    (with-cljs-compiler :none ['p.ns]
      (fn [compiler]
        (swap! compiler assoc-in [:cljs.analyzer/namespaces 'p.ns :defs]
               {'declared {:declared true}
                'early {:fn-var true}
                'later {:fn-var true}
                'a-macro {:fn-var true :macro true}
                'a-value {}})
        (intern (create-ns 'cljs.analyzer) '*file-defs* (atom #{'early}))
        (try
          (is (= '[(var p.ns/declared) (var p.ns/later)]
                 (@#'core/pending-vars {:ns {:name 'p.ns}})))
          (finally (remove-ns 'cljs.analyzer))))))
  (testing "clj: none"
    (is (nil? (@#'core/pending-vars nil)))))

(deftest typed-check-without-typed-clojure
  (testing "Typed Clojure not on the classpath (this suite): a definition whose body contradicts its output schema prints nothing, emits no check, never loads the bridge"
    (let [err (java.io.StringWriter.)]
      (binding [*err* err
                *ns* (the-ns 'defn-typed.core-test)
                *file* "defn_typed/core_test.clj"]
        (eval '(defn-typed.core/defn-typed mistyped {:n :int} -> :string n)))
      (is (= "" (str err))))
    (is (not-any? #(and (seq? %) (= 'defn-typed.core/typed-check! (first %)))
                  (macroexpand-1 '(defn-typed.core/defn-typed f {:n :int} -> :string n))))
    (is (nil? (find-ns 'defn-typed.typed-clojure)))))

(defn- root-error
  "[message ex-data] of the innermost cause of e."
  [e]
  (let [root (last (take-while some? (iterate ex-cause e)))]
    [(ex-message root) (ex-data root)]))

(defn- load-error
  "root-error of loading source (the forms of namespace defn-typed.schema-cases, as a string) as the
   file path, or nil when it loads; the namespace removed after."
  [path source]
  (try (clojure.lang.Compiler/load (java.io.StringReader. source) path (peek (str/split path #"/")))
       nil
       (catch Throwable e (root-error e))
       (finally (remove-ns 'defn-typed.schema-cases))))

(def ^:private cases-ns "(ns defn-typed.schema-cases (:require [defn-typed.core :refer [defn-typed]]))\n")

(deftest invalid-schema-fails-the-definition
  (testing "malli loaded: a row schema malli cannot build fails the file at expansion, one line: the function, the row, the unknown name and the nearest known one, malli's error key and data, file:line"
    (let [thrown (try (require 'defn-typed.schema-typo) nil
                      (catch Throwable e e))
          [message data] (root-error thrown)]
      (try
        (is (= :macro-syntax-check (:clojure.error/phase (ex-data thrown))))
        (is (= (str "defn-typed: defn-typed.schema-typo/order-total — invalid schema for :qty: unknown schema :it (did you mean :int?)"
                    " — :malli.core/invalid-schema {:schema :it} (test/defn_typed/schema_typo.clj:11)")
               message))
        (is (= {:type :defn-typed.core/invalid-schema :fn 'defn-typed.schema-typo/order-total :row :qty :schema [:it {:min 1 :default 1}]
                :malli/error {:type :malli.core/invalid-schema :message :malli.core/invalid-schema
                              :data {:schema :it :form [:it {:min 1 :default 1}]}}}
               data))
        (finally
          (core/forget-ns! 'defn-typed.schema-typo)
          (swap! @#'core/pending-meta dissoc 'defn-typed.schema-typo/order-total)
          (remove-ns 'defn-typed.schema-typo)))))
  (testing "the nearest known name within 2 edits, else no hint; the output schema the same way"
    (is (= [(str "defn-typed: defn-typed.schema-cases/f — invalid schema for :s: unknown schema :strng (did you mean :string?)"
                 " — :malli.core/invalid-schema {:schema :strng} (defn_typed/schema_cases.clj:2)")]
           (take 1 (load-error "defn_typed/schema_cases.clj" (str cases-ns "(defn-typed f {:s :strng} -> :any s)")))))
    (is (= [(str "defn-typed: defn-typed.schema-cases/f — invalid schema for :x: unknown schema :xyzq"
                 " — :malli.core/invalid-schema {:schema :xyzq} (defn_typed/schema_cases.clj:2)")]
           (take 1 (load-error "defn_typed/schema_cases.clj" (str cases-ns "(defn-typed f {:x [:vector :xyzq]} -> :any x)")))))
    (is (= [(str "defn-typed: defn-typed.schema-cases/f — invalid schema for the output: unknown schema :it (did you mean :int?)"
                 " — :malli.core/invalid-schema {:schema :it} (defn_typed/schema_cases.clj:2)")
            {:type :defn-typed.core/invalid-schema :fn 'defn-typed.schema-cases/f :output true :schema :it
             :malli/error {:type :malli.core/invalid-schema :message :malli.core/invalid-schema
                           :data {:schema :it :form :it}}}]
           (load-error "defn_typed/schema_cases.clj" (str cases-ns "(defn-typed f {:n :int} -> :it n)")))))
  (testing "any other malli error: its key and data, no hint"
    (is (= [(str "defn-typed: defn-typed.schema-cases/f — invalid schema for :n: :malli.core/child-error"
                 " {:type :maybe, :properties nil, :children [:int :int], :min 1, :max 1} (defn_typed/schema_cases.clj:2)")]
           (take 1 (load-error "defn_typed/schema_cases.clj" (str cases-ns "(defn-typed f {:n [:maybe :int :int]} -> :any n)"))))))
  (testing "a schema held in a var is judged as the definition loads, at the var's line"
    (is (= [(str "defn-typed: defn-typed.schema-cases/f — invalid schema for :a: unknown schema :it (did you mean :int?)"
                 " — :malli.core/invalid-schema {:schema :it} (defn_typed/schema_cases.clj:3)")]
           (take 1 (load-error "defn_typed/schema_cases.clj" (str cases-ns "(def Bad [:it])\n(defn-typed f {:a Bad} -> :int 1)")))))
    (is (nil? (load-error "defn_typed/schema_cases.clj" (str cases-ns "(def Good [:int {:min 1}])\n(defn-typed f {:a Good} -> :int a)")))))
  (testing "an unknown qualified keyword (a custom registry's name) is trusted at expansion and judged once loaded (check-var-schemas!)"
    (try
      (clojure.lang.Compiler/load (java.io.StringReader. (str cases-ns "(defn-typed f {:id :user/id} -> :any id)"))
                                  "defn_typed/schema_cases.clj" "schema_cases.clj")
      (is (= [(str "defn-typed: defn-typed.schema-cases/f — invalid schema for :id: unknown schema :user/id"
                   " — :malli.core/invalid-schema {:schema :user/id} (defn_typed/schema_cases.clj:2)")]
             (take 1 (try (core/check-var-schemas! (resolve 'defn-typed.schema-cases/f)) nil
                          (catch Exception e (root-error e))))))
      (finally (remove-ns 'defn-typed.schema-cases))))
  (testing "valid schemas: check-var-schemas! returns the var"
    (is (= #'padded (core/check-var-schemas! #'padded)))))

(def ^:private no-default-schema
  [:map {:closed true}
   [:id :int] [:kind :keyword] [:title [:maybe :string]]
   [:tags [:vector :string]] [:items [:sequential [:map [:price :int] [:qty :int]]]]])

(def ^:private defaulted-schema
  [:map [:id :int] [:qty [:int {:default 1}]] [:items [:sequential [:map [:q [:int {:default 2}]]]]]])

(defmacro ^:private visited-rows
  "[result n]: the value of expr and how many rows fill-row was asked to fill meanwhile."
  [expr]
  `(let [n# (atom 0)
         fill-row# @#'core/fill-row
         result# (with-redefs [core/fill-row (fn [m# row#] (swap! n# inc) (fill-row# m# row#))] ~expr)]
     [result# @n#]))

(deftest with-defaults-no-default-schema-returns-input
  (testing "a schema that holds no :default anywhere gives the very map back, with no row looked at, the first call as the later ones"
    (let [props {:id 1 :kind :a :title nil :tags ["x"] :items [{:price 1 :qty 2}]}]
      (dotimes [_ 3]
        (let [[result visited] (visited-rows (core/with-defaults no-default-schema props))]
          (is (identical? props result))
          (is (= 0 visited))))))
  (testing "a row-value of such a row type: the key's own value, no row looked at"
    (let [row [:items [:sequential [:map [:price :int] [:qty :int]]]]
          m {:items [{:price 1 :qty 2}]}
          [result visited] (visited-rows (core/row-value row m))]
      (is (identical? (:items m) result))
      (is (= 0 visited))))
  (testing "nil props read as {}, as before"
    (is (= {} (core/with-defaults no-default-schema nil)))))

(deftest with-defaults-defaulted-schema-unchanged
  (testing "a schema holding a :default keeps filling: absent keys, nested items, explicit nil stays"
    (is (= {:id 1 :qty 1 :items [{:q 2} {:q 5}]}
           (core/with-defaults defaulted-schema {:id 1 :items [{} {:q 5}]})))
    (is (= {:id 1 :qty nil :items []} (core/with-defaults defaulted-schema {:id 1 :qty nil :items []})))
    (is (= 3 (second (visited-rows (core/with-defaults defaulted-schema {:id 1 :items []})))))
    (is (= 1 (core/row-value [:qty [:int {:default 1}]] {})))
    (is (= [{:q 2}] (core/row-value [:items [:sequential [:map [:q [:int {:default 2}]]]]] {:items [{}]})))))
