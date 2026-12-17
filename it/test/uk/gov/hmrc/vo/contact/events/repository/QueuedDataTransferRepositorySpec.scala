/*
 * Copyright 2026 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package uk.gov.hmrc.vo.contact.events.repository

import org.bson.types.ObjectId
import org.mongodb.scala.bson.collection.immutable.Document
import org.mongodb.scala.{ReadPreference, SingleObservableFuture}
import uk.gov.hmrc.vo.contact.events.models.QueuedDataTransfer
import uk.gov.hmrc.vo.contact.events.util.LightweightITFixture.aQueuedDataTransfer
import uk.gov.hmrc.vo.unit.test.db.MongoDBAppSpec

import java.time.Instant
import java.time.temporal.ChronoUnit

class QueuedDataTransferRepositorySpec extends MongoDBAppSpec[QueuedDataTransfer, QueuedDataTransferRepository]:

  "QueuedDataTransferRepository" should {
    "save item to DB and read it back" in {
      val item = aQueuedDataTransfer()
      mongoRepository.insert(item).futureValue

      val itemFromDb = mongoRepository.findById(item._id).futureValue

      itemFromDb shouldBe Some(item)
    }

    "replace an existing item when inserted with the same id" in {
      val item = aQueuedDataTransfer()
      mongoRepository.insert(item).futureValue

      val updatedItem = item.copy(firstError = Some(Instant.now.truncatedTo(ChronoUnit.MILLIS)))
      mongoRepository.insert(updatedItem).futureValue

      mongoRepository.findById(item._id).futureValue shouldBe Some(updatedItem)
    }

    "Update firstError time" in {
      val item = aQueuedDataTransfer()
      mongoRepository.insert(item).futureValue

      val errorTime = Instant.now.truncatedTo(ChronoUnit.MILLIS)

      mongoRepository.updateTime(item._id, errorTime).futureValue

      val itemFromDatabase = mongoRepository.findById(item._id).futureValue

      itemFromDatabase.get.firstError shouldBe Some(errorTime)
    }

    "fail to update firstError when the item does not exist" in {
      val missingId = new ObjectId()

      mongoRepository.updateTime(missingId, Instant.now).failed.futureValue shouldBe a[IllegalStateException]
    }

    "return none when an item cannot be found" in {
      mongoRepository.findById(new ObjectId()).futureValue shouldBe None
    }

    "remove an item by id" in {
      val item = aQueuedDataTransfer()
      mongoRepository.insert(item).futureValue

      mongoRepository.removeById(item._id).futureValue

      mongoRepository.findById(item._id).futureValue shouldBe None
    }

    "return the requested number of items using the supplied read preference" in {
      val items = (1 to 3).map(_ => aQueuedDataTransfer())
      items.foreach(mongoRepository.insert(_).futureValue)

      val batch = mongoRepository.findBatch(2, ReadPreference.primaryPreferred()).futureValue

      batch should have size 2
    }

    "count items in the queue" in {
      mongoRepository.collection.deleteMany(Document()).toFutureOption().futureValue
      mongoRepository.count.futureValue shouldBe Some(0L)
      mongoRepository.insert(aQueuedDataTransfer()).futureValue

      mongoRepository.count.futureValue shouldBe Some(1L)
    }

    "return items in createdAt order" in {
      mongoRepository.collection.deleteMany(Document()).toFutureOption().futureValue

      val now   = Instant.now.truncatedTo(ChronoUnit.MILLIS)
      val items = List(
        aQueuedDataTransfer().copy(createdAt = now.plusSeconds(2)),
        aQueuedDataTransfer().copy(createdAt = now),
        aQueuedDataTransfer().copy(createdAt = now.plusSeconds(1))
      )
      items.foreach(mongoRepository.insert(_).futureValue)

      val batch = mongoRepository.findBatch(3).futureValue

      batch.map(_._id) shouldBe items.sortBy(_.createdAt).map(_._id)
    }

    "Get batch of elements" in {
      val items = (1 to 20).map(_ => aQueuedDataTransfer()).toList

      mongoRepository.collection.deleteMany(Document()).toFutureOption().futureValue

      mongoRepository.collection.insertMany(items).toFutureOption().futureValue

      val res = mongoRepository.findBatch().futureValue

      res should have size 10

      items should contain allElementsOf res
    }
  }
